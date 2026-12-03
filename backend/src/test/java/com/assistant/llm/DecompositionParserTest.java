package com.assistant.llm;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The LLM's decomposition reply is untrusted input: parse what's usable, never throw. */
class DecompositionParserTest {

    private final DecompositionParser parser = new DecompositionParser(new ObjectMapper());

    @Test
    void readsAWellFormedReplyEvenInsideProseOrACodeFence() {
        String reply = """
            Here is the analysis:
            ```json
            {"question_type": "multi_condition_decision",
             "intent": "Check Merit Scholarship eligibility",
             "facts": {"year": 3, "gpa": 8.2, "gpa_scale": null, "has_sports_scholarship": true,
                       "topics": ["scholarship", "gpa"]},
             "decisions": ["merit_eligibility", "scholarship_strength"]}
            ```""";

        Decomposition d = parser.parse(reply);

        assertThat(d.fallback()).isFalse();
        assertThat(d.questionType()).isEqualTo(QuestionType.MULTI_CONDITION_DECISION);
        assertThat(d.intent()).isEqualTo("Check Merit Scholarship eligibility");
        assertThat(d.facts()).containsEntry("year", 3L).containsEntry("gpa", 8.2)
            .containsEntry("has_sports_scholarship", true).containsEntry("topics", List.of("scholarship", "gpa"))
            .doesNotContainKey("gpa_scale");   // nulls mean "not stated" and are dropped
        assertThat(d.decisions()).containsExactly("merit_eligibility", "scholarship_strength");
    }

    @Test
    void dropsInventedDecisionsAndUnknownTypesInsteadOfFailing() {
        Decomposition d = parser.parse("""
            {"question_type": "something_new", "facts": {"nested": {"x": 1}, "year": "two"},
             "decisions": ["approve_loan", "policy_category", "policy_category"]}""");

        assertThat(d.fallback()).isFalse();
        assertThat(d.questionType()).isEqualTo(QuestionType.DIRECT_INFO);
        assertThat(d.facts()).containsOnlyKeys("year");     // kept as text; the decision layer validates types
        assertThat(d.decisions()).containsExactly("policy_category");
    }

    @Test
    void unreadableReplyFallsBackToDirectInfoWithNoDecisions() {
        for (String reply : new String[] {null, "", "I can't help with that.", "{\"question_type\": \"policy\", "}) {
            Decomposition d = parser.parse(reply);
            assertThat(d.fallback()).as(String.valueOf(reply)).isTrue();
            assertThat(d.questionType()).isEqualTo(QuestionType.DIRECT_INFO);
            assertThat(d.decisions()).isEmpty();
            assertThat(d.facts()).isEmpty();
        }
    }
}
