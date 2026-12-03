package com.assistant.llm;

import java.util.List;
import java.util.Map;

/**
 * Output of LLM call #1 (question understanding), after defensive parsing.
 *
 * @param questionType classification of the question
 * @param intent       one-sentence restatement of what the visitor wants to know
 * @param facts        the visitor's own circumstances as stated in the question (e.g. year,
 *                     gpa), only the facts actually stated; untyped JSON values here, typed and
 *                     validated by the decision layer
 * @param decisions    catalog names of the System 1 decisions the question calls for
 * @param fallback     true when the model's output couldn't be used and this is the safe default
 * @param note         why the fallback was used; null otherwise
 */
public record Decomposition(
    QuestionType questionType,
    String intent,
    Map<String, Object> facts,
    List<String> decisions,
    boolean fallback,
    String note) {

    /** The safe default: a plain information question that needs no structured decision. */
    public static Decomposition fallback(String reason) {
        return new Decomposition(QuestionType.DIRECT_INFO, null, Map.of(), List.of(), true, reason);
    }

    public boolean needsDecisions() {
        return !decisions.isEmpty();
    }
}
