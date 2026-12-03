package com.assistant.decision;

import java.util.List;
import java.util.Map;
import org.jeasy.rules.api.Facts;

/**
 * Where a decision's rules write their result. Put into the Easy Rules {@link Facts} under
 * {@link #FACT}; one instance per evaluation.
 *
 * <p>An error is final: Easy Rules logs an exception from a rule's condition and moves on to
 * the next rule, so without this a crashing condition could fall through to a catch-all rule
 * and produce a confident wrong answer.
 */
final class DecisionOutcome {

    static final String FACT = "decisionOutcome";

    private DecisionResult.Status status;
    private Object value;
    private String reason;
    private List<String> missingFacts = List.of();
    private String rule;
    private boolean failed;

    static DecisionOutcome of(Facts facts) {
        return facts.get(FACT);
    }

    void decide(String rule, Object value, String reason) {
        set(DecisionResult.Status.DECIDED, rule, value, reason, List.of());
    }

    void insufficient(String rule, List<String> missingFacts, String reason) {
        set(DecisionResult.Status.INSUFFICIENT_FACTS, rule, null, reason, missingFacts);
    }

    synchronized void fail(String rule, Exception error) {
        failed = true;
        this.status = DecisionResult.Status.ERROR;
        this.rule = rule;
        this.value = null;
        this.reason = "The rule could not be evaluated (" + error.getClass().getSimpleName() + ").";
        this.missingFacts = List.of();
    }

    private synchronized void set(DecisionResult.Status status, String rule, Object value, String reason,
                                  List<String> missingFacts) {
        if (failed) {
            return;
        }
        this.status = status;
        this.rule = rule;
        this.value = value;
        this.reason = reason;
        this.missingFacts = List.copyOf(missingFacts);
    }

    synchronized DecisionResult toResult(DecisionRule decision, Map<String, Object> factsUsed) {
        if (status == null) {
            return new DecisionResult(decision.name(), decision.type(), DecisionResult.Status.ERROR, null,
                "No rule applied.", factsUsed, List.of(), null);
        }
        return new DecisionResult(decision.name(), decision.type(), status, value, reason, factsUsed, missingFacts,
            rule);
    }
}
