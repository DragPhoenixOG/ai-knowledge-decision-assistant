package com.assistant.decision;

import java.util.List;
import java.util.Map;

/**
 * The output of one System 1 decision rule. Computed by plain Java logic from typed facts,
 * never by an LLM; the answer-generation prompt receives it as an input.
 *
 * @param name         catalog name, e.g. {@code merit_eligibility}
 * @param type         BOOLEAN, CHOICE or SCORE
 * @param status       DECIDED, or why there is no value
 * @param value        {@code Boolean} for BOOLEAN, the chosen option for CHOICE, {@code Integer} 0–100
 *                     for SCORE; {@code null} unless DECIDED
 * @param reason       human-readable explanation of how the value was reached
 * @param factsUsed    the fact values the rule read
 * @param missingFacts facts the rule needed but the visitor didn't state
 * @param rule         the Easy Rules rule that fired, e.g. {@code merit_eligibility.not_eligible}
 */
public record DecisionResult(
    String name,
    DecisionType type,
    Status status,
    Object value,
    String reason,
    Map<String, Object> factsUsed,
    List<String> missingFacts,
    String rule) {

    public enum Status {
        /** The rule produced a value. */
        DECIDED,
        /** Required facts were missing or unusable, so no value was produced. */
        INSUFFICIENT_FACTS,
        /** The rule threw; the other rules still ran. */
        ERROR
    }
}
