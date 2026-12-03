package com.assistant.pipeline;

import com.assistant.decision.DecisionResult;
import java.util.List;

/** Request/response bodies for the public POST /api/ask endpoint. */
public final class AskDtos {

    private AskDtos() {
    }

    public record AskRequest(String assistantToken, String question) {
    }

    /**
     * @param outcome        ANSWERED, or NOT_IN_KNOWLEDGE_BASE when nothing relevant was found
     *                       (a normal answer, styled differently by the UI, not an error)
     * @param references     the document pages the answer is based on
     * @param decisionsUsed  results of the System 1 decision rules that took part, if any
     */
    public record AskResponse(String answer, Outcome outcome, List<Reference> references,
                              List<DecisionResult> decisionsUsed) {
    }

    public enum Outcome {
        ANSWERED,
        NOT_IN_KNOWLEDGE_BASE
    }

    public record Reference(String document, int page) {
    }
}
