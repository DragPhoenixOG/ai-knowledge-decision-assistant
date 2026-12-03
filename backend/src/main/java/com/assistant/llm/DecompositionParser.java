package com.assistant.llm;

import com.assistant.decision.DecisionCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Turns the decomposition call's raw reply into a {@link Decomposition}, never throwing.
 *
 * <p>Model output is untrusted input: the JSON may be wrapped in prose or a code fence,
 * fields may be missing or of the wrong type, and decision names may be invented. Anything
 * unusable is dropped; if no JSON object can be read at all, the result is
 * {@link Decomposition#fallback}: a direct-info question with no structured decisions.
 */
@Component
public class DecompositionParser {

    private static final Logger log = LoggerFactory.getLogger(DecompositionParser.class);

    private static final int MAX_FACTS = 20;
    private static final int MAX_TEXT = 300;
    private static final int MAX_LIST_ITEMS = 10;

    private final ObjectMapper objectMapper;

    public DecompositionParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public Decomposition parse(String raw) {
        try {
            JsonNode root = objectMapper.readTree(extractJsonObject(raw));
            if (root == null || !root.isObject()) {
                return fallback("Reply was not a JSON object", raw);
            }
            QuestionType type = QuestionType.fromJson(root.path("question_type").asText(null));
            String intent = root.path("intent").isTextual() ? truncate(root.path("intent").asText().strip()) : null;
            return new Decomposition(type, intent, readFacts(root.path("facts")), readDecisions(root.path("decisions")),
                false, null);
        } catch (Exception e) {
            return fallback("Reply could not be parsed as JSON (" + e.getClass().getSimpleName() + ")", raw);
        }
    }

    private Decomposition fallback(String reason, String raw) {
        log.warn("Decomposition fallback: {}. Reply started with: {}", reason,
            raw == null ? "null" : truncate(raw.strip()));
        return Decomposition.fallback(reason);
    }

    /** The outermost {...} span, so code fences or surrounding prose don't matter. */
    static String extractJsonObject(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("empty reply");
        }
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalArgumentException("no JSON object in reply");
        }
        return raw.substring(start, end + 1);
    }

    /** Keeps scalar values and lists of scalars; drops nulls, nested objects and oversized input. */
    private static Map<String, Object> readFacts(JsonNode facts) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (!facts.isObject()) {
            return result;
        }
        Iterator<Map.Entry<String, JsonNode>> fields = facts.fields();
        while (fields.hasNext() && result.size() < MAX_FACTS) {
            Map.Entry<String, JsonNode> field = fields.next();
            Object value = scalar(field.getValue());
            if (value == null && field.getValue().isArray()) {
                List<Object> items = new ArrayList<>();
                for (JsonNode item : field.getValue()) {
                    Object scalar = scalar(item);
                    if (scalar != null && items.size() < MAX_LIST_ITEMS) {
                        items.add(scalar);
                    }
                }
                value = items.isEmpty() ? null : List.copyOf(items);
            }
            if (value != null) {
                result.put(truncate(field.getKey()), value);
            }
        }
        return result;
    }

    private static Object scalar(JsonNode node) {
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isIntegralNumber() && node.canConvertToLong()) {
            return node.longValue();
        }
        if (node.isNumber()) {
            return node.doubleValue();
        }
        if (node.isTextual() && !node.asText().isBlank()) {
            return truncate(node.asText().strip());
        }
        return null;
    }

    /** Only names in the decision catalog, each once; anything else is ignored. */
    private static List<String> readDecisions(JsonNode decisions) {
        List<String> result = new ArrayList<>();
        if (!decisions.isArray()) {
            return result;
        }
        for (JsonNode item : decisions) {
            String name = item.asText("").strip();
            if (DecisionCatalog.names().contains(name) && !result.contains(name)) {
                result.add(name);
            } else if (!name.isEmpty() && !result.contains(name)) {
                log.warn("Ignoring unknown decision requested by the LLM: {}", truncate(name));
            }
        }
        return List.copyOf(result);
    }

    private static String truncate(String text) {
        return text.length() <= MAX_TEXT ? text : text.substring(0, MAX_TEXT);
    }
}
