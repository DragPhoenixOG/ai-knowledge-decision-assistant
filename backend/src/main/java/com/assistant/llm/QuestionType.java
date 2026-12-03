package com.assistant.llm;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Arrays;
import java.util.Locale;

/** How the decomposition call classified a question. */
public enum QuestionType {
    DIRECT_INFO,
    POLICY,
    PROCEDURAL,
    MULTI_CONDITION_DECISION,
    COMPARISON,
    UNANSWERABLE;

    /** The value used in prompts and JSON, e.g. {@code multi_condition_decision}. */
    @JsonValue
    public String json() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Lenient parse: accepts any case and hyphens; unknown values become DIRECT_INFO. */
    public static QuestionType fromJson(String value) {
        if (value == null) {
            return DIRECT_INFO;
        }
        String normalized = value.strip().replace('-', '_').replace(' ', '_').toUpperCase(Locale.ROOT);
        return Arrays.stream(values()).filter(t -> t.name().equals(normalized)).findFirst().orElse(DIRECT_INFO);
    }
}
