package com.assistant.decision;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The named System 1 decisions the application can compute. This is the single list both
 * sides share: the decomposition prompt shows it to the LLM (which may only <em>request</em>
 * decisions by name), and the rule engine maps each name to the Easy Rules rule that
 * computes it.
 */
public final class DecisionCatalog {

    public static final String MERIT_ELIGIBILITY = "merit_eligibility";
    public static final String POLICY_CATEGORY = "policy_category";
    public static final String SCHOLARSHIP_STRENGTH = "scholarship_strength";

    /** One catalog entry, as described to the LLM. */
    public record Entry(String name, DecisionType type, String description) {
    }

    public static final List<Entry> ENTRIES = List.of(
        new Entry(MERIT_ELIGIBILITY, DecisionType.BOOLEAN,
            "whether the visitor is eligible for the Merit Scholarship. Uses year, gpa, gpa_scale, "
                + "has_sports_scholarship and has_other_scholarship. Request it when they ask whether "
                + "they qualify for the Merit Scholarship."),
        new Entry(POLICY_CATEGORY, DecisionType.CHOICE,
            "which policy category the question falls under: academic, financial, disciplinary or "
                + "general. Uses topics. Request it for policy questions and eligibility questions."),
        new Entry(SCHOLARSHIP_STRENGTH, DecisionType.SCORE,
            "how strongly the visitor's profile supports a scholarship application, 0-100. Uses gpa, "
                + "year and extracurricular_activities. Request it when they ask about their chances "
                + "or how strong their application is."));

    private static final Set<String> NAMES = ENTRIES.stream().map(Entry::name).collect(Collectors.toUnmodifiableSet());

    private DecisionCatalog() {
    }

    public static Set<String> names() {
        return NAMES;
    }

    public static Optional<Entry> find(String name) {
        return ENTRIES.stream().filter(e -> e.name().equals(name)).findFirst();
    }

    /** The catalog as it appears in the decomposition prompt. */
    public static String promptText() {
        return ENTRIES.stream()
            .map(e -> "  " + e.name() + " (" + e.type().name().toLowerCase() + ") - " + e.description())
            .collect(Collectors.joining("\n"));
    }
}
