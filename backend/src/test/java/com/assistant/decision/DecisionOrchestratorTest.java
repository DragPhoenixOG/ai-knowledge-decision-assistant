package com.assistant.decision;

import static org.assertj.core.api.Assertions.assertThat;

import com.assistant.decision.DecisionResult.Status;
import com.assistant.llm.Decomposition;
import com.assistant.llm.QuestionType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jeasy.rules.api.Rule;
import org.jeasy.rules.api.Rules;
import org.jeasy.rules.core.RuleBuilder;
import org.junit.jupiter.api.Test;

/**
 * Phase 7 acceptance. The orchestrator is built from the three rule classes alone: there is
 * no LLM client, no Spring context and no network here, so nothing it does can be an LLM call.
 */
class DecisionOrchestratorTest {

    private static final List<String> ALL = List.of(DecisionCatalog.MERIT_ELIGIBILITY,
        DecisionCatalog.POLICY_CATEGORY, DecisionCatalog.SCHOLARSHIP_STRENGTH);

    /** "I'm a 3rd year student with a GPA of 8.2 and I already have a sports scholarship..." */
    private static final Decomposition SCHOLARSHIP_EXAMPLE = new Decomposition(
        QuestionType.MULTI_CONDITION_DECISION, "Check Merit Scholarship eligibility",
        Map.of("year", 3L, "gpa", 8.2, "has_sports_scholarship", true, "topics", List.of("scholarship", "gpa")),
        ALL, false, null);

    @Test
    void scholarshipExampleReturnsAllThreeDecisionTypesWithinMilliseconds() {
        DecisionOrchestrator orchestrator = realRules();
        orchestrator.run(SCHOLARSHIP_EXAMPLE);   // warm-up: class loading, thread start

        long started = System.nanoTime();
        List<DecisionResult> results = orchestrator.run(SCHOLARSHIP_EXAMPLE);
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;

        assertThat(elapsedMs).isLessThan(50);
        assertThat(results).extracting(DecisionResult::name).containsExactlyElementsOf(ALL);
        assertThat(results).extracting(DecisionResult::type)
            .containsExactly(DecisionType.BOOLEAN, DecisionType.CHOICE, DecisionType.SCORE);
        assertThat(results).allSatisfy(r -> assertThat(r.status()).isEqualTo(Status.DECIDED));
        assertThat(results).extracting(DecisionResult::value).containsExactly(false, "FINANCIAL", 66);

        // Most questions need no structured decision: nothing runs.
        assertThat(orchestrator.run(Decomposition.fallback("direct info"))).isEmpty();
        orchestrator.destroy();
    }

    @Test
    void independentDecisionsRunInParallel() {
        Set<String> threads = ConcurrentHashMap.newKeySet();
        DecisionOrchestrator orchestrator = new DecisionOrchestrator(List.of(
            slow(new MeritScholarshipEligibilityRule(), threads),
            slow(new PolicyCategoryRule(), threads),
            slow(new ScholarshipStrengthScoreRule(), threads)));

        long started = System.nanoTime();
        List<DecisionResult> results = orchestrator.run(SCHOLARSHIP_EXAMPLE);
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;

        // Each decision takes 300 ms: one after another would be 900 ms or more.
        assertThat(elapsedMs).isLessThan(600);
        assertThat(threads).hasSize(3);
        assertThat(results).extracting(DecisionResult::value).containsExactly(false, "FINANCIAL", 66);
        orchestrator.destroy();
    }

    @Test
    void aFailingRuleBecomesAnErrorResultAndTheOthersStillReturn() {
        DecisionRule broken = new DelegatingRule(new PolicyCategoryRule(), List.of(new RuleBuilder()
            .name("policy_category.broken").priority(0)
            .when(facts -> { throw new IllegalStateException("bug in a rule"); })
            .then(facts -> { })
            .build()));
        DecisionOrchestrator orchestrator = new DecisionOrchestrator(List.of(
            new MeritScholarshipEligibilityRule(), broken, new ScholarshipStrengthScoreRule()));

        List<DecisionResult> results = orchestrator.run(SCHOLARSHIP_EXAMPLE);

        assertThat(results).extracting(DecisionResult::status)
            .containsExactly(Status.DECIDED, Status.ERROR, Status.DECIDED);
        // The catch-all "general" rule must not have answered in place of the broken one.
        assertThat(results.get(1).value()).isNull();
        assertThat(results.get(1).rule()).isEqualTo("policy_category.broken");
        orchestrator.destroy();
    }

    // ---------------------------------------------------------------- helpers

    private static DecisionOrchestrator realRules() {
        return new DecisionOrchestrator(List.of(new MeritScholarshipEligibilityRule(), new PolicyCategoryRule(),
            new ScholarshipStrengthScoreRule()));
    }

    /** The real decision, preceded by a rule whose condition takes 300 ms and never applies. */
    private static DecisionRule slow(DecisionRule real, Set<String> threads) {
        return new DelegatingRule(real, List.of(new RuleBuilder()
            .name(real.name() + ".slow").priority(0)
            .when(facts -> {
                threads.add(Thread.currentThread().getName());
                try {
                    Thread.sleep(300);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return false;
            })
            .then(facts -> { })
            .build()));
    }

    /** A real decision with extra rules registered in front of its own. */
    private record DelegatingRule(DecisionRule real, List<Rule> extra) implements DecisionRule {

        @Override
        public String name() {
            return real.name();
        }

        @Override
        public DecisionType type() {
            return real.type();
        }

        @Override
        public List<String> inputs() {
            return real.inputs();
        }

        @Override
        public Rules rules() {
            List<Object> all = new ArrayList<>(extra);
            real.rules().forEach(all::add);
            return new Rules(all.toArray());
        }
    }
}
