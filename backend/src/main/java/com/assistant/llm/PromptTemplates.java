package com.assistant.llm;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * The LLM prompts, kept as plain-text files under {@code src/main/resources/prompts/} so they
 * can be read and reviewed on their own. Placeholders are written {@code {{name}}}.
 */
@Component
public class PromptTemplates {

    public static final String DECOMPOSITION_SYSTEM = "decomposition-system";
    public static final String DECOMPOSITION_USER = "decomposition-user";
    public static final String ANSWER_SYSTEM = "answer-system";
    public static final String ANSWER_USER = "answer-user";

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([a-z_]+)}}");

    private final Map<String, String> templates = new LinkedHashMap<>();

    public PromptTemplates() {
        for (String name : new String[] {DECOMPOSITION_SYSTEM, DECOMPOSITION_USER, ANSWER_SYSTEM, ANSWER_USER}) {
            templates.put(name, load(name));
        }
    }

    /**
     * Fills every placeholder in one pass, so text inside a value (a visitor's question, a
     * document excerpt) is never itself treated as a placeholder.
     */
    public String render(String name, Map<String, String> values) {
        String template = templates.get(name);
        if (template == null) {
            throw new IllegalArgumentException("Unknown prompt template: " + name);
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder(template.length() + 2048);
        while (matcher.find()) {
            String value = values.get(matcher.group(1));
            if (value == null) {
                throw new IllegalArgumentException("No value for {{" + matcher.group(1) + "}} in prompt " + name);
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(out);
        return out.toString().strip();
    }

    private static String load(String name) {
        try (InputStream in = new ClassPathResource("prompts/" + name + ".txt").getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Missing prompt template prompts/" + name + ".txt", e);
        }
    }
}
