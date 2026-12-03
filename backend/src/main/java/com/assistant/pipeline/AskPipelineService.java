package com.assistant.pipeline;

import com.assistant.common.ApiException;
import com.assistant.config.AppProperties;
import com.assistant.pipeline.AskDtos.AskResponse;
import com.assistant.pipeline.AskDtos.Outcome;
import com.assistant.tenant.AssistantService;
import com.assistant.tenant.ResolvedAssistant;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Answers a visitor's question for the organization behind an assistant token.
 *
 * <p>Current state: steps 1–2 of the pipeline (resolve the token, validate the question)
 * are real; the answer is a fixed connection message. Retrieval, LLM decomposition, the
 * System 1 decision rules and answer generation are added in later phases.
 */
@Service
public class AskPipelineService {

    private final AssistantService assistantService;
    private final int maxQuestionLength;

    public AskPipelineService(AssistantService assistantService, AppProperties props) {
        this.assistantService = assistantService;
        this.maxQuestionLength = props.ask().maxQuestionLength();
    }

    public AskResponse process(String assistantToken, String question) {
        // 1. Organization identification: the token is checked against the database on every call.
        ResolvedAssistant assistant = assistantService.resolveOrThrow(assistantToken);

        // 2. Reject empty or oversized questions.
        if (question == null || question.isBlank()) {
            throw ApiException.badRequest("EMPTY_QUESTION", "Please type a question.");
        }
        String trimmed = question.strip();
        if (trimmed.length() > maxQuestionLength) {
            throw ApiException.badRequest("QUESTION_TOO_LONG",
                "Questions can be at most " + maxQuestionLength + " characters.");
        }

        return new AskResponse(
            "You're connected to the " + assistant.organizationName() + " assistant. "
                + "Answering from the knowledge base is being set up and will be available soon.",
            Outcome.ANSWERED, List.of(), List.of());
    }
}
