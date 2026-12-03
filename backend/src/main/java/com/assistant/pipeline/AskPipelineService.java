package com.assistant.pipeline;

import com.assistant.common.ApiException;
import com.assistant.config.AppProperties;
import com.assistant.decision.DecisionResult;
import com.assistant.knowledgebase.RetrievalResult;
import com.assistant.knowledgebase.RetrievalService;
import com.assistant.knowledgebase.RetrievedChunk;
import com.assistant.llm.Decomposition;
import com.assistant.llm.LlmClient;
import com.assistant.pipeline.AskDtos.AskResponse;
import com.assistant.pipeline.AskDtos.Outcome;
import com.assistant.tenant.AssistantService;
import com.assistant.tenant.ResolvedAssistant;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Answers a visitor's question for the organization behind an assistant token.
 *
 * <p>Current state: token → organization, validation, tenant-scoped retrieval, LLM call #1
 * (decomposition) and LLM call #2 (grounded answer) are real. The System 1 decision step
 * between the two LLM calls is added in Phase 7, logging in Phase 8.
 */
@Service
public class AskPipelineService {

    private final AssistantService assistantService;
    private final RetrievalService retrievalService;
    private final LlmClient llm;
    private final int maxQuestionLength;

    public AskPipelineService(AssistantService assistantService, RetrievalService retrievalService, LlmClient llm,
                              AppProperties props) {
        this.assistantService = assistantService;
        this.retrievalService = retrievalService;
        this.llm = llm;
        this.maxQuestionLength = props.ask().maxQuestionLength();
    }

    public AskResponse process(String assistantToken, String question) {
        // 1. Organization identification: the token is checked against the database on every call.
        ResolvedAssistant assistant = assistantService.resolveOrThrow(assistantToken);

        // 2. Reject empty or oversized questions.
        String trimmed = validate(question);

        // 3. Retrieval over this organization's chunks only. Nothing relevant: answer
        //    "not in the knowledge base" without asking the LLM to improvise.
        RetrievalResult retrieval = retrievalService.search(assistant.organizationId(), trimmed);
        if (!retrieval.relevant()) {
            return notInKnowledgeBase(assistant);
        }
        List<RetrievedChunk> chunks = retrieval.relevantChunks();

        // 4. LLM call #1: classify, extract facts, name the structured decisions needed.
        Decomposition decomposition = llm.understand(trimmed, chunks);

        // 5. System 1 decisions: Phase 7.
        List<DecisionResult> decisions = List.of();

        // 6. LLM call #2: grounded answer from the chunks (and decision results).
        String answer = llm.generateAnswer(trimmed, decomposition, decisions, chunks);
        if (LlmClient.NOT_IN_KNOWLEDGE_BASE.equals(answer)) {
            return notInKnowledgeBase(assistant);
        }

        // 7. References: the retrieved pages the answer actually cites.
        return new AskResponse(answer, Outcome.ANSWERED, Citations.referencesFor(answer, chunks), decisions);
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

    private static AskResponse notInKnowledgeBase(ResolvedAssistant assistant) {
        return new AskResponse(
            "I couldn't find the answer to that in " + assistant.organizationName() + "'s documents. "
                + "Try rephrasing your question, or contact " + assistant.organizationName() + " directly.",
            Outcome.NOT_IN_KNOWLEDGE_BASE, List.of(), List.of());
    }
}
