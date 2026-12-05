package com.assistant.pipeline;

import com.assistant.common.ApiException;
import com.assistant.config.AppProperties;
import com.assistant.decision.DecisionOrchestrator;
import com.assistant.decision.DecisionResult;
import com.assistant.llm.ConversationTurn;
import com.assistant.knowledgebase.Document;
import com.assistant.knowledgebase.DocumentRepository;
import com.assistant.knowledgebase.DocumentStatus;
import com.assistant.knowledgebase.EmbeddingException;
import com.assistant.knowledgebase.PublicDocumentLinks;
import com.assistant.knowledgebase.RetrievalResult;
import com.assistant.knowledgebase.RetrievalService;
import com.assistant.knowledgebase.RetrievedChunk;
import com.assistant.llm.Decomposition;
import com.assistant.llm.LlmClient;
import com.assistant.llm.LlmException;
import com.assistant.pipeline.AskDtos.AskResponse;
import com.assistant.pipeline.AskDtos.Outcome;
import com.assistant.pipeline.AskDtos.Reference;
import com.assistant.tenant.AssistantService;
import com.assistant.tenant.ResolvedAssistant;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Answers a visitor's question for the organization behind an assistant token:
 *
 * <ol>
 *   <li>token → organization (401 if unknown)</li>
 *   <li>reject an empty or oversized question (400); keep only the last few turns of the chat
 *       history the client sent along</li>
 *   <li>small talk (a greeting, thanks, "who are you?") is answered here, with no search and
 *       no references</li>
 *   <li>hybrid retrieval over this organization's chunks only (a follow-up question is also
 *       searched together with the earlier questions)</li>
 *   <li>LLM call #1: decomposition (question type, facts, decisions needed)</li>
 *   <li>System 1: the rule engine runs the requested decisions, in parallel; none for most
 *       direct-information questions</li>
 *   <li>LLM call #2: the answer, grounded in the chunks and the decision results. It depends on
 *       call #1 only through those results, and most questions need none, so it is started at
 *       the same time as call #1, without decisions. If call #1 then asks for decisions, that
 *       early answer is cancelled and the answer is written again with the results. Either way
 *       an answer never sees anything but the decisions System 1 actually made.
 *       ({@code ASK_PARALLEL_ANSWER=false} runs the calls one after the other.)</li>
 *   <li>references: the retrieved pages the answer cites, numbered: each citation in the text
 *       becomes a marker such as [1] that links to the PDF page</li>
 *   <li>audit: {@code qa_log} and {@code usage_events}</li>
 *   <li>response: answer, references, decisionsUsed</li>
 * </ol>
 *
 * <p>The log line for each question gives the time spent in each stage, to show where a slow
 * answer's time went.
 *
 * <p>Not transactional: no database connection is held across the Bedrock calls. A failure
 * in any stage is still logged as UNABLE_TO_ANSWER and then rethrown for
 * {@code GlobalExceptionHandler} to turn into a clean JSON error.
 */
@Service
public class AskPipelineService {

    private static final Logger log = LoggerFactory.getLogger(AskPipelineService.class);

    private final AssistantService assistantService;
    private final RetrievalService retrievalService;
    private final LlmClient llm;
    private final DecisionOrchestrator decisionOrchestrator;
    private final AskAuditService audit;
    private final PublicDocumentLinks documentLinks;
    private final DocumentRepository documents;
    private final AppProperties.Ask settings;
    private final int maxQuestionLength;
    /** Runs the early answer calls; each waits on the network, so a virtual thread apiece. */
    private final ExecutorService answerExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public AskPipelineService(AssistantService assistantService, RetrievalService retrievalService, LlmClient llm,
                              DecisionOrchestrator decisionOrchestrator, AskAuditService audit,
                              PublicDocumentLinks documentLinks, DocumentRepository documents,
                              AppProperties props) {
        this.assistantService = assistantService;
        this.retrievalService = retrievalService;
        this.llm = llm;
        this.decisionOrchestrator = decisionOrchestrator;
        this.audit = audit;
        this.documentLinks = documentLinks;
        this.documents = documents;
        this.settings = props.ask();
        this.maxQuestionLength = settings.maxQuestionLength();
        log.info("Answer call {}", settings.parallelAnswer()
            ? "starts together with the decomposition call (ASK_PARALLEL_ANSWER=true)"
            : "waits for the decomposition call (ASK_PARALLEL_ANSWER=false)");
    }

    @PreDestroy
    void shutdown() {
        answerExecutor.shutdownNow();
    }

    public AskResponse process(String assistantToken, String question) {
        return process(assistantToken, question, List.of());
    }

    /** A question that passed the checks of {@link #prepare} and has been counted as asked. */
    public record Question(ResolvedAssistant assistant, String assistantToken, String text,
                           List<ConversationTurn> history) {
    }

    /**
     * @param history the visitor's earlier turns in this chat, as the client sent them; may be
     *                null. Used to understand a follow-up question, never as a source.
     */
    public AskResponse process(String assistantToken, String question, List<ConversationTurn> history) {
        return answer(prepare(assistantToken, question, history), null);
    }

    /**
     * Steps 1-2, which are quick and can be refused with an HTTP error before any answer is
     * started: the organization behind the token (401) and the question itself (400). A
     * question that passes is counted as asked.
     *
     * @param history the visitor's earlier turns in this chat, as the client sent them; may be
     *                null. Used to understand a follow-up question, never as a source.
     */
    public Question prepare(String assistantToken, String question, List<ConversationTurn> history) {
        // 1. Organization identification: the token is checked against the database on every call.
        ResolvedAssistant assistant = assistantService.resolveOrThrow(assistantToken);

        // 2. Reject empty or oversized questions (not counted as asked).
        String trimmed = validate(question);
        audit.questionAsked(assistant.organizationId());

        List<ConversationTurn> earlier = ConversationHistory.clean(history, settings.maxHistoryTurns(),
            maxQuestionLength, settings.maxHistoryAnswerLength());
        return new Question(assistant, assistantToken, trimmed, earlier);
    }

    /**
     * Steps 3-9 for a prepared question.
     *
     * @param listener receives the answer while it is being written; null if only the finished
     *                 answer is wanted
     */
    public AskResponse answer(Question question, AnswerListener listener) {
        ResolvedAssistant assistant = question.assistant();
        Run run = new Run(assistant, question.assistantToken(), question.text(), question.history(), listener);
        try {
            AskResponse response = run.execute();
            log.info("Ask for organization {}: {} in {} ms ({} earlier turn(s), {} decision(s), {} reference(s); {})",
                assistant.organizationId(), response.outcome(), run.elapsedMillis(), question.history().size(),
                response.decisionsUsed().size(), response.references().size(), run.timings());
            return response;
        } catch (RuntimeException e) {
            // The visitor gets a clean error from GlobalExceptionHandler; the row records
            // how far the pipeline got (answer null = failed).
            log.warn("Ask for organization {} failed after {} ms ({}): {}", assistant.organizationId(),
                run.elapsedMillis(), run.timings(), e.toString());
            audit.questionFinished(assistant, question.text(), run.decomposition, run.decisions, null, null,
                QaOutcome.FAILED);
            throw e;
        }
    }

    /** Steps 3-9 for one question; keeps what each stage produced for the audit row. */
    private final class Run {

        private final ResolvedAssistant assistant;
        private final String assistantToken;
        private final String question;
        private final List<ConversationTurn> history;
        private final AnswerListener listener;
        private Decomposition decomposition;
        private List<DecisionResult> decisions;
        // When each stage ended (System.nanoTime()); 0 = not reached.
        private final long started = System.nanoTime();
        private long retrieved;
        private long decided;
        private long answered;
        private String answerMode = "";
        private boolean smallTalk;

        private Run(ResolvedAssistant assistant, String assistantToken, String question,
                    List<ConversationTurn> history, AnswerListener listener) {
            this.assistant = assistant;
            this.assistantToken = assistantToken;
            this.question = question;
            this.history = history;
            this.listener = listener;
        }

        private AskResponse execute() {
            Optional<SmallTalk.Kind> kind = SmallTalk.classify(question);
            if (kind.isPresent()) {
                return smallTalk(kind.get());
            }

            // 3. Retrieval over this organization's chunks only. Nothing relevant: answer
            //    "not in the knowledge base" without asking the LLM to improvise.
            RetrievalResult retrieval;
            try {
                retrieval = retrievalService.search(assistant.organizationId(), question,
                    ConversationHistory.questions(history));
            } catch (EmbeddingException e) {
                // To a visitor any Bedrock outage is the same: one code, LLM_UNAVAILABLE.
                throw new LlmException("Could not embed the question", e);
            }
            if (!retrieval.relevant()) {
                return notInKnowledgeBase();
            }
            List<RetrievedChunk> chunks = retrieval.relevantChunks();
            retrieved = System.nanoTime();

            // 6 (early). LLM call #2 as it would be with no decisions, so it runs alongside call #1.
            //    When streaming, its text is held back until it is known to be the one to show.
            LiveAnswer earlyText = listener == null ? null : liveAnswer(chunks);
            Future<String> early = settings.parallelAnswer()
                ? answerExecutor.submit(() -> write(List.of(), chunks, earlyText))
                : null;
            String answer;
            try {
                // 4. LLM call #1: classify, extract facts, name the structured decisions needed.
                decomposition = llm.understand(question, history, chunks);

                // 5. System 1: deterministic rules decide; empty when no decision was requested.
                decisions = decisionOrchestrator.run(decomposition);
                decided = System.nanoTime();

                // 6. LLM call #2: grounded answer from the chunks and the decision results. With
                //    no decisions the early answer had exactly this prompt, so it is used as is.
                if (early != null && decisions.isEmpty()) {
                    answerMode = "started in parallel";
                    if (earlyText != null) {
                        earlyText.open();
                    }
                    answer = await(early);
                } else {
                    if (early != null) {
                        early.cancel(true);
                        answerMode = "rewritten with the decisions";
                    }
                    LiveAnswer text = listener == null ? null : liveAnswer(chunks);
                    if (text != null) {
                        text.open();
                    }
                    answer = write(decisions, chunks, text);
                }
                answered = System.nanoTime();
            } finally {
                if (early != null) {
                    early.cancel(true); // a no-op once it has finished
                }
            }
            if (LlmClient.NOT_IN_KNOWLEDGE_BASE.equals(answer)) {
                return notInKnowledgeBase();
            }

            // 7. References: the retrieved pages the answer cites, as numbered links.
            Citations.Cited cited = Citations.cite(answer, chunks, page -> documentLinks.pageUrl(
                assistantToken, page.documentId(), page.page()));
            answer = cited.answer();
            List<Reference> references = cited.references();

            // 8. Audit, then 9. respond.
            audit.questionFinished(assistant, question, decomposition, decisions, answer, references,
                QaOutcome.ANSWERED);
            return new AskResponse(answer, Outcome.ANSWERED, references, decisions);
        }

        private AskResponse smallTalk(SmallTalk.Kind kind) {
            smallTalk = true;
            String message = SmallTalk.reply(kind, assistant.organizationName(), topics());
            audit.questionFinished(assistant, question, null, null, message, List.of(), QaOutcome.ANSWERED);
            return new AskResponse(message, Outcome.ANSWERED, List.of(), List.of());
        }

        private AskResponse notInKnowledgeBase() {
            String name = assistant.organizationName();
            String message = "Sorry, I couldn't find the answer to that in " + SmallTalk.possessive(name)
                + " documents. " + SmallTalk.offer(name, topics()) + " You could also try rephrasing your"
                + " question, or contact " + name + " directly.";
            audit.questionFinished(assistant, question, decomposition, decisions, message, List.of(),
                QaOutcome.NOT_IN_KNOWLEDGE_BASE);
            // Decisions are not returned: without a grounded answer they would be unexplained.
            return new AskResponse(message, Outcome.NOT_IN_KNOWLEDGE_BASE, List.of(), List.of());
        }

        /** LLM call #2, streamed into {@code text} if the visitor is watching it being written. */
        private String write(List<DecisionResult> decisions, List<RetrievedChunk> chunks, LiveAnswer text) {
            return text == null
                ? llm.generateAnswer(question, history, decisions, chunks)
                : llm.streamAnswer(question, history, decisions, chunks, text::append);
        }

        /** Readable titles of the organization's ready documents, to say what can be asked. */
        private List<String> topics() {
            return documents.findAllByOrganizationIdOrderByUploadedAtDesc(assistant.organizationId()).stream()
                .filter(d -> d.getStatus() == DocumentStatus.READY)
                .map(Document::getFilename)
                .map(Citations::title)
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
        }

        private LiveAnswer liveAnswer(List<RetrievedChunk> chunks) {
            return new LiveAnswer(chunks, page -> documentLinks.pageUrl(assistantToken, page.documentId(), page.page()),
                listener);
        }

        private long elapsedMillis() {
            return (System.nanoTime() - started) / 1_000_000;
        }

        /**
         * Where the time went, e.g. "retrieval 140 ms, analysis 2300 ms, answer +450 ms (started
         * in parallel)". The answer's figure is how much longer it took once the analysis was done.
         */
        private String timings() {
            if (smallTalk) {
                return "small talk, answered without a search";
            }
            if (retrieved == 0) {
                return "stopped in retrieval";
            }
            StringBuilder out = new StringBuilder("retrieval ").append(millis(started, retrieved)).append(" ms");
            if (decided == 0) {
                return out.append(", stopped in analysis").toString();
            }
            out.append(", analysis ").append(millis(retrieved, decided)).append(" ms");
            if (answered == 0) {
                return out.append(", stopped in the answer").toString();
            }
            out.append(", answer +").append(millis(decided, answered)).append(" ms");
            return answerMode.isEmpty() ? out.toString() : out.append(" (").append(answerMode).append(")").toString();
        }
    }

    private static long millis(long from, long to) {
        return (to - from) / 1_000_000;
    }

    /** The early answer's result; its failure is rethrown as the call's own exception. */
    private static String await(Future<String> answer) {
        try {
            return answer.get();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw new LlmException("The answer call failed", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("Interrupted while waiting for the answer", e);
        }
    }

    private String validate(String question) {
        if (question == null || question.isBlank()) {
            throw ApiException.badRequest("EMPTY_QUESTION", "Please type a question.");
        }
        String trimmed = question.strip();
        if (trimmed.length() > maxQuestionLength) {
            throw ApiException.badRequest("QUESTION_TOO_LONG",
                "Questions can be at most " + maxQuestionLength + " characters.");
        }
        return trimmed;
    }
}
