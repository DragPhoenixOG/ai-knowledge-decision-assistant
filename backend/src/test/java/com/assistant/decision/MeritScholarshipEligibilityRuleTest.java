package com.assistant.decision;

import static org.assertj.core.api.Assertions.assertThat;

import com.assistant.decision.DecisionResult.Status;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MeritScholarshipEligibilityRuleTest extends RuleTestSupport {

    @Test
    void eligibleWhenEveryCriterionHoldsIncludingExactlyAtTheThresholds() {
        DecisionResult atThresholds = evaluate(MERIT, Map.of("year", 2, "gpa", 7.5, "has_sports_scholarship", false));
        assertThat(atThresholds.status()).isEqualTo(Status.DECIDED);
        assertThat(atThresholds.value()).isEqualTo(true);
        assertThat(atThresholds.rule()).isEqualTo("merit_eligibility.eligible");

        DecisionResult noScholarshipMentioned = evaluate(MERIT, Map.of("year", 3, "gpa", 8.2));
        assertThat(noScholarshipMentioned.value()).isEqualTo(true);
        assertThat(noScholarshipMentioned.reason()).contains("assumed none");
    }

    @Test
    void theScholarshipExampleIsIneligibleBecauseOfTheSportsScholarship() {
        DecisionResult example = evaluate(MERIT, Map.of("year", 3, "gpa", 8.2, "has_sports_scholarship", true));
        assertThat(example.status()).isEqualTo(Status.DECIDED);
        assertThat(example.value()).isEqualTo(false);
        assertThat(example.rule()).isEqualTo("merit_eligibility.not_eligible");
        assertThat(example.reason()).contains("Sports Scholarship").doesNotContain("below the minimum");
        assertThat(example.factsUsed()).containsEntry("year", 3).containsEntry("gpa", 8.2)
            .containsEntry("hasSportsScholarship", true);

        // Just under both thresholds: every failed criterion is named.
        DecisionResult belowBoth = evaluate(MERIT, Map.of("year", 1, "gpa", 7.49));
        assertThat(belowBoth.value()).isEqualTo(false);
        assertThat(belowBoth.reason()).contains("year 1 is below the minimum of year 2", "GPA 7.49 is below the minimum of 7.5");
    }

    @Test
    void missingOrWrongScaleGpaIsNotDecidedRatherThanGuessed() {
        DecisionResult noGpa = evaluate(MERIT, Map.of("year", 3));
        assertThat(noGpa.status()).isEqualTo(Status.INSUFFICIENT_FACTS);
        assertThat(noGpa.value()).isNull();
        assertThat(noGpa.missingFacts()).containsExactly("gpa");

        DecisionResult fourPointScale = evaluate(MERIT, Map.of("year", 3, "gpa", 3.6, "gpa_scale", 4));
        assertThat(fourPointScale.status()).isEqualTo(Status.INSUFFICIENT_FACTS);
        assertThat(fourPointScale.reason()).contains("10-point scale", "3.6 out of 4");
    }
}
