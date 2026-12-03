package com.assistant.llm;

import com.assistant.decision.DecisionCatalog;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON schema for the decomposition reply, sent as {@code output_config.format} so models
 * with structured outputs always return valid JSON of this shape. The enums come from
 * {@link QuestionType} and {@link DecisionCatalog}, so the schema can't drift from the code.
 */
final class DecompositionSchema {

    static final Map<String, Object> SCHEMA = build();

    private DecompositionSchema() {
    }

    private static Map<String, Object> build() {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("year", nullable("integer"));
        facts.put("gpa", nullable("number"));
        facts.put("gpa_scale", nullable("number"));
        facts.put("has_sports_scholarship", nullable("boolean"));
        facts.put("has_other_scholarship", nullable("boolean"));
        facts.put("extracurricular_activities", nullable("integer"));
        facts.put("topics", Map.of("type", "array", "items", Map.of("type", "string")));

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("question_type", Map.of("type", "string",
            "enum", Arrays.stream(QuestionType.values()).map(QuestionType::json).toList()));
        properties.put("intent", Map.of("type", "string"));
        properties.put("facts", object(facts));
        properties.put("decisions", Map.of("type", "array",
            "items", Map.of("type", "string", "enum", List.copyOf(DecisionCatalog.names()))));
        return object(properties);
    }

    private static Map<String, Object> nullable(String type) {
        return Map.of("anyOf", List.of(Map.of("type", type), Map.of("type", "null")));
    }

    private static Map<String, Object> object(Map<String, Object> properties) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.copyOf(properties.keySet()));
        schema.put("additionalProperties", false);
        return schema;
    }
}
