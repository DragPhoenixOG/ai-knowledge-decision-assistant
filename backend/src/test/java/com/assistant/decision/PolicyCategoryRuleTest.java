package com.assistant.decision;

import static org.assertj.core.api.Assertions.assertThat;

import com.assistant.decision.DecisionResult.Status;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PolicyCategoryRuleTest extends RuleTestSupport {

    @Test
    void picksOneCategoryFromTheTopicsWithDisciplinaryTakingPrecedence() {
        assertThat(category(List.of("scholarship", "gpa"))).isEqualTo("FINANCIAL");   // financial before academic
        assertThat(category(List.of("attendance"))).isEqualTo("ACADEMIC");
        assertThat(category(List.of("tuition fees"))).isEqualTo("FINANCIAL");         // phrase + plural
        assertThat(category(List.of("scholarship", "plagiarism"))).isEqualTo("DISCIPLINARY");
        assertThat(category(List.of("parking"))).isEqualTo("GENERAL");

        DecisionResult result = evaluate(CATEGORY, Map.of("topics", List.of("plagiarism", "scholarship")));
        assertThat(result.rule()).isEqualTo("policy_category.disciplinary");
        assertThat(result.reason()).contains("'plagiarism'", "DISCIPLINARY");
    }

    @Test
    void noTopicsIsInsufficient() {
        DecisionResult result = evaluate(CATEGORY, Map.of("year", 3));
        assertThat(result.status()).isEqualTo(Status.INSUFFICIENT_FACTS);
        assertThat(result.missingFacts()).containsExactly("topics");
    }

    private static Object category(List<String> topics) {
        DecisionResult result = evaluate(CATEGORY, Map.of("topics", topics));
        assertThat(result.status()).isEqualTo(Status.DECIDED);
        return result.value();
    }
}
