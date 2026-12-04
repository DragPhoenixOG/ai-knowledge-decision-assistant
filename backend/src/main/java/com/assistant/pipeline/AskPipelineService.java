package com.assistant.pipeline;

import com.assistant.common.ApiException;
import com.assistant.config.AppProperties;
import com.assistant.decision.DecisionOrchestrator;
import com.assistant.decision.DecisionResult;
import com.assistant.llm.ConversationTurn;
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
import java.util.List;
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
 *   <li>hybrid retrieval over this organization's chunks only (a follow-up question is also
 *       searched together with the earlier questions)</li>
 *   <li>LLM call #1: decomposition (question type, facts, decisions needed)</li>
 *   <li>System 1: the rule engine runs the requested decisions, in parallel; none for most
 *       direct-information questions</li>
 *   <li>LLM call #2: the answer, grounded in the chunks and the decision results</li>
 *   <li>references: the retrieved pages the answer cites, numbered: each citation in the text
 *       becomes a marker such as [1] that links to the PDF page</li>
 *   <li>audit: {@code qa_log} and {@code usage_events}</li>
 *   <li>response: answer, references, decisionsUsed</li>
 * </ol>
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
    private final AppProperties.Ask settings;
    private final int maxQuestionLength;

    public AskPipelineService(AssistantService assistantService, RetrievalService retrievalService, LlmClient llm,
                              DecisionOrchestrator decisionOrchestrator, AskAuditService audit,
                              PublicDocumentLinks documentLinks, AppProperties props) {
        this.assistantService = assistantService;
        this.retrievalService = retrievalService;
        this.llm = llm;
        this.decisionOrchestrator = decisionOrchestrator;
        this.audit = audit;
        this.documentLinks = documentLinks;
        this.settings = props.ask();
        this.maxQuestionLength = settings.maxQuestionLength();
    }

    public AskResponse process(String assistantToken, String question) {
        return process(assistantToken, question, List.of());
    }

    /**
     * @param history the visitor's earlier turns in this chat, as the client sent them; may be
     *                null. Used to understand a follow-up question, never as a source.
     */
    public AskResponse process(String assistantToken, String question, List<ConversationTurn> history) {
        // 1. Organization identification: the token is checked against the database on every call.
        ResolvedAssistant assistant = assistantService.resolveOrThrow(assistantToken);

        // 2. Reject empty or oversized questions (not counted as asked).
        String trimmed = validate(question);
        audit.questionAsked(assistant.organizationId());

        List<ConversationTurn> earlier = ConversationHistory.clean(history, settings.maxHistoryTurns(),
            maxQuestionLength, settings.maxHistoryAnswerLength());

        long start = System.nanoTime();
        Run run = new Run(assistant, assistantToken, trimmed, earlier);
        try {
            AskResponse response = run.execute();
            log.info("Ask for organization {}: {} in {} ms ({} earlier turn(s), {} decision(s), {} reference(s))",
                assistant.organizationId(), response.outcome(), (System.nanoTime() - start) / 1_000_000,
                earlier.size(), response.decisionsUsed().size(), response.references().size());
            return response;
        } catch (RuntimeException e) {
            // The visitor gets a clean error from GlobalExceptionHandler; the row records
            // how far the pipeline got (answer null = failed).
            log.warn("Ask for organization {} failed after {} ms: {}", assistant.organizationId(),
                (System.nanoTime() - start) / 1_000_000, e.toString());
            audit.questionFinished(assistant, trimmed, run.decomposition, run.decisions, null, null,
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
        private Decomposition decomposition;
        private List<DecisionResult> decisions;

        private Run(ResolvedAssistant assistant, String assistantToken, String question,
                    List<ConversationTurn> history) {
            this.assistant = assistant;
            this.assistantToken = assistantToken;
            this.question = question;
            this.history = history;
        }

        private AskResponse execute() {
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

            // 4. LLM call #1: classify, extract facts, name the structured decisions needed.
            decomposition = llm.understand(question, history, chunks);

            // 5. System 1: deterministic rules decide; empty when no decision was requested.
            decisions = decisionOrchestrator.run(decomposition);

            // 6. LLM call #2: grounded answer from the chunks and the decision results.
            String answer = llm.generateAnswer(question, history, decomposition, decisions, chunks);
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

        private AskResponse notInKnowledgeBase() {
            String name = assistant.organizationName();
            String message = "I couldn't find the answer to that in " + name + "'s documents. "
                + "Try rephrasing your question, or contact " + name + " directly.";
            audit.questionFinished(assistant, question, decomposition, decisions, message, List.of(),
                QaOutcome.NOT_IN_KNOWLEDGE_BASE);
            // Decisions are not returned: without a grounded answer they would be unexplained.
            return new AskResponse(message, Outcome.NOT_IN_KNOWLEDGE_BASE, List.of(), List.of());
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
