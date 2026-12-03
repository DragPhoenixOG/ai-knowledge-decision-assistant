package com.assistant.decision;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;

/** Evaluates one decision's Easy Rules directly against facts: no LLM, no HTTP, no Spring. */
abstract class RuleTestSupport {

    static final MeritScholarshipEligibilityRule MERIT = new MeritScholarshipEligibilityRule();
    static final PolicyCategoryRule CATEGORY = new PolicyCategoryRule();
    static final ScholarshipStrengthScoreRule STRENGTH = new ScholarshipStrengthScoreRule();
    static final DecisionOrchestrator ORCHESTRATOR = new DecisionOrchestrator(List.of(MERIT, CATEGORY, STRENGTH));

    /** Facts as the LLM decomposition delivers them (snake_case JSON values). */
    static DecisionResult evaluate(DecisionRule rule, Map<String, Object> llmFacts) {
        return ORCHESTRATOR.evaluate(rule, DecisionFacts.from(llmFacts));
    }

    @AfterAll
    static void noCleanupNeeded() {
        // The orchestrator's pool threads are daemons; evaluate() runs on the test thread.
    }
}
