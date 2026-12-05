package com.assistant.pipeline;

import com.assistant.decision.DecisionResult;
import com.assistant.llm.ConversationTurn;
import java.util.List;

/** Request/response bodies for the public POST /api/ask endpoint. */
public final class AskDtos {

    private AskDtos() {
    }

    /**
     * @param history the visitor's earlier questions and answers in this chat, oldest first;
     *                optional. The server keeps no conversation: the client sends it back each
     *                time, and only the last few turns are used.
     */
    public record AskRequest(String assistantToken, String question, List<ConversationTurn> history) {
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

    /**
     * One cited page.
     *
     * @param number   the marker in the answer that points here: 1 for "[1]"
     * @param document the PDF's file name
     * @param title    a readable name for it, without ".pdf" or underscores
     * @param page     1-based page number
     * @param url      opens the cited page as a one-page PDF, through a signed link that expires
     *                 ({@code PublicDocumentLinks}); null when cited-page links are off
     */
    public record Reference(int number, String document, String title, int page, String url) {
    }
}
