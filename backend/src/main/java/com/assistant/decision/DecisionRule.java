package com.assistant.decision;

import java.util.List;
import org.jeasy.rules.api.Rules;

/**
 * One named System 1 decision from the {@link DecisionCatalog}, expressed as a small set of
 * prioritised Easy Rules rules. The engine fires the first rule (lowest priority number) whose
 * condition holds; that rule writes the result to the {@link DecisionOutcome} fact.
 *
 * <p>Pure Java: no I/O, no LLM, no shared mutable state, so decisions can run in parallel.
 */
public interface DecisionRule {

    /** Catalog name, e.g. {@code merit_eligibility}. */
    String name();

    DecisionType type();

    /** The fact names this decision reads (see {@link DecisionFacts}). */
    List<String> inputs();

    /** The Easy Rules rules that make up this decision. */
    Rules rules();
}
