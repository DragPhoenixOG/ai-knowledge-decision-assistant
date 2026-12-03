package com.assistant.decision;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jeasy.rules.api.Facts;

/**
 * The typed, validated facts the decision rules evaluate, built from the LLM decomposition's
 * untyped {@code facts} JSON.
 *
 * <p>This is the boundary between the two kinds of AI: the LLM only <em>extracts</em> what the
 * visitor said; from here on everything is plain Java. Values of the wrong type or outside a
 * plausible range are dropped (and the rules then report them as missing) rather than guessed.
 * A GPA on a scale other than the policy's 10-point scale is rejected with a note, not
 * converted.
 */
public record DecisionFacts(
    Integer year,
    Double gpa,
    Boolean hasSportsScholarship,
    Boolean hasOtherScholarship,
    Integer extracurricularActivities,
    List<String> topics,
    Map<String, String> rejected) {

    // Names under which the facts are put into the Easy Rules Facts.
    public static final String YEAR = "year";
    public static final String GPA = "gpa";
    public static final String HAS_SPORTS_SCHOLARSHIP = "hasSportsScholarship";
    public static final String HAS_OTHER_SCHOLARSHIP = "hasOtherScholarship";
    public static final String EXTRACURRICULAR_ACTIVITIES = "extracurricularActivities";
    public static final String TOPICS = "topics";
    /** The whole record, so a rule can read the rejection notes. */
    public static final String SELF = "decisionFacts";

    /** The GPA scale the scholarship policy is written in. */
    public static final double POLICY_GPA_SCALE = 10.0;

    /** Maps the decomposition's snake_case JSON facts into typed facts. */
    public static DecisionFacts from(Map<String, Object> raw) {
        Map<String, String> rejected = new LinkedHashMap<>();

        Integer year = wholeNumber(raw.get("year"), 1, 10);
        Integer activities = wholeNumber(raw.get("extracurricular_activities"), 0, 50);

        Double gpa = decimal(raw.get("gpa"));
        Double scale = decimal(raw.get("gpa_scale"));
        if (gpa != null && scale != null && scale != POLICY_GPA_SCALE) {
            rejected.put("gpa", "a GPA on the 10-point scale is needed (" + format(gpa) + " out of "
                + format(scale) + " was given)");
            gpa = null;
        } else if (gpa != null && (gpa < 0 || gpa > POLICY_GPA_SCALE)) {
            rejected.put("gpa", "a GPA between 0 and 10 is needed (" + format(gpa) + " was given)");
            gpa = null;
        }

        List<String> topics = new ArrayList<>();
        if (raw.get("topics") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String s && !s.isBlank()) {
                    topics.add(s.strip().toLowerCase(Locale.ROOT));
                }
            }
        }
        return new DecisionFacts(year, gpa, bool(raw.get("has_sports_scholarship")),
            bool(raw.get("has_other_scholarship")), activities, List.copyOf(topics), Map.copyOf(rejected));
    }

    /** A fresh Easy Rules {@link Facts} (one per evaluation, so parallel rules share nothing mutable). */
    public Facts toFacts() {
        Facts facts = new Facts();
        putIfPresent(facts, YEAR, year);
        putIfPresent(facts, GPA, gpa);
        putIfPresent(facts, HAS_SPORTS_SCHOLARSHIP, hasSportsScholarship);
        putIfPresent(facts, HAS_OTHER_SCHOLARSHIP, hasOtherScholarship);
        putIfPresent(facts, EXTRACURRICULAR_ACTIVITIES, extracurricularActivities);
        if (!topics.isEmpty()) {
            facts.put(TOPICS, topics);
        }
        facts.put(SELF, this);
        return facts;
    }

    /** The named facts that are present, for {@link DecisionResult#factsUsed()}. */
    public Map<String, Object> select(List<String> names) {
        Map<String, Object> all = new LinkedHashMap<>();
        all.put(YEAR, year);
        all.put(GPA, gpa);
        all.put(HAS_SPORTS_SCHOLARSHIP, hasSportsScholarship);
        all.put(HAS_OTHER_SCHOLARSHIP, hasOtherScholarship);
        all.put(EXTRACURRICULAR_ACTIVITIES, extracurricularActivities);
        all.put(TOPICS, topics.isEmpty() ? null : topics);
        Map<String, Object> selected = new LinkedHashMap<>();
        for (String name : names) {
            if (all.get(name) != null) {
                selected.put(name, all.get(name));
            }
        }
        return selected;
    }

    /** "gpa" or "gpa (a GPA on the 10-point scale is needed (3.6 out of 4 was given))". */
    public String describeMissing(String llmFactName) {
        String note = rejected.get(llmFactName);
        return note == null ? llmFactName : llmFactName + " (" + note + ")";
    }

    static String format(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }

    private static void putIfPresent(Facts facts, String name, Object value) {
        if (value != null) {
            facts.put(name, value);   // Easy Rules facts can't hold null: absent means "not stated"
        }
    }

    private static Integer wholeNumber(Object value, int min, int max) {
        Double number = decimal(value);
        if (number == null || number != Math.rint(number) || number < min || number > max) {
            return null;
        }
        return number.intValue();
    }

    private static Double decimal(Object value) {
        if (value instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? d : null;
        }
        if (value instanceof String s) {
            try {
                return decimal(Double.parseDouble(s.strip()));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static Boolean bool(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof String s) {
            return switch (s.strip().toLowerCase(Locale.ROOT)) {
                case "true", "yes" -> Boolean.TRUE;
                case "false", "no" -> Boolean.FALSE;
                default -> null;
            };
        }
        return null;
    }
}
