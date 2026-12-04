package com.assistant.pipeline;

import com.assistant.llm.ConversationTurn;
import java.util.ArrayList;
import java.util.List;

/**
 * Cleans the chat history a client sends with a question. It is untrusted input, so it is
 * never rejected for its shape, only cut down: empty turns are dropped, only the last few are
 * kept, and long questions and answers are shortened.
 */
final class ConversationHistory {

    private ConversationHistory() {
    }

    static List<ConversationTurn> clean(List<ConversationTurn> history, int maxTurns, int maxQuestionLength,
                                        int maxAnswerLength) {
        if (history == null || maxTurns <= 0) {
            return List.of();
        }
        List<ConversationTurn> turns = new ArrayList<>();
        for (ConversationTurn turn : history) {
            if (turn != null && turn.question() != null && !turn.question().isBlank()) {
                turns.add(new ConversationTurn(cut(turn.question(), maxQuestionLength),
                    cut(turn.answer() == null ? "" : turn.answer(), maxAnswerLength)));
            }
        }
        return List.copyOf(turns.subList(Math.max(0, turns.size() - maxTurns), turns.size()));
    }

    static List<String> questions(List<ConversationTurn> history) {
        return history.stream().map(ConversationTurn::question).toList();
    }

    private static String cut(String text, int max) {
        String stripped = text.strip();
        return stripped.length() <= max ? stripped : stripped.substring(0, max).strip() + " …";
    }
}
