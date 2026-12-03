package com.assistant.decision;

import static org.assertj.core.api.Assertions.assertThat;

import com.assistant.decision.DecisionResult.Status;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ScholarshipStrengthScoreRuleTest extends RuleTestSupport {

    @Test
    void scoreIsTheWeightedSumOfItsSubFactors() {
        assertThat(ScholarshipStrengthScoreRule.GPA_WEIGHT + ScholarshipStrengthScoreRule.YEAR_WEIGHT
            + ScholarshipStrengthScoreRule.EXTRACURRICULAR_WEIGHT).isEqualTo(1.0);

        // The scholarship example: 50 x 0.82 + 20 x 3/4 + 30 x 1/3 (the sports scholarship) = 66.
        DecisionResult example = evaluate(STRENGTH, Map.of("year", 3, "gpa", 8.2, "has_sports_scholarship", true));
        assertThat(example.status()).isEqualTo(Status.DECIDED);
        assertThat(example.value()).isEqualTo(66);
        assertThat(example.reason()).startsWith("66/100 (moderate)")
            .contains("41 of 50 points", "15 of 20", "10 of 30");

        // Sub-scores cap at full marks: a perfect profile is exactly 100.
        assertThat(evaluate(STRENGTH, Map.of("year", 5, "gpa", 10, "extracurricular_activities", 7)).value())
            .isEqualTo(100);
    }

    @Test
    void missingYearIsInsufficient() {
        DecisionResult result = evaluate(STRENGTH, Map.of("gpa", 9.1));
        assertThat(result.status()).isEqualTo(Status.INSUFFICIENT_FACTS);
        assertThat(result.missingFacts()).containsExactly("year");
        assertThat(result.value()).isNull();
    }
}
