package com.assistant.decision;

import static com.assistant.decision.DecisionFacts.GPA;
import static com.assistant.decision.DecisionFacts.HAS_OTHER_SCHOLARSHIP;
import static com.assistant.decision.DecisionFacts.HAS_SPORTS_SCHOLARSHIP;
import static com.assistant.decision.DecisionFacts.YEAR;

import java.util.ArrayList;
import java.util.List;
import org.jeasy.rules.api.Facts;
import org.jeasy.rules.api.Rules;
import org.jeasy.rules.core.RuleBuilder;
import org.springframework.stereotype.Component;

/**
 * BOOLEAN decision {@code merit_eligibility}: eligible only if
 * {@code year >= 2 && gpa >= 7.5 && !hasConflictingScholarship}, where a conflicting
 * scholarship is the Sports Scholarship or any other university-funded scholarship.
 *
 * <p>Rules, in priority order (the first that applies decides):
 * <ol>
 *   <li>{@code merit_eligibility.missing_facts}: year or GPA not stated → INSUFFICIENT_FACTS</li>
 *   <li>{@code merit_eligibility.eligible}: all three criteria met → true</li>
 *   <li>{@code merit_eligibility.not_eligible}: otherwise → false, listing every failed criterion</li>
 * </ol>
 * A scholarship the visitor doesn't mention is assumed not held, and the reason says so.
 */
@Component
public class MeritScholarshipEligibilityRule implements DecisionRule {

    public static final int MIN_YEAR = 2;
    public static final double MIN_GPA = 7.5;

    private final Rules rules = new Rules(
        new RuleBuilder()
            .name("merit_eligibility.missing_facts")
            .description("Year of study and GPA are both needed")
            .priority(1)
            .when(facts -> !hasFact(facts, YEAR) || !hasFact(facts, GPA))
            .then(facts -> {
                DecisionFacts all = facts.get(DecisionFacts.SELF);
                List<String> missing = new ArrayList<>();
                if (!hasFact(facts, YEAR)) {
                    missing.add("year");
                }
                if (!hasFact(facts, GPA)) {
                    missing.add("gpa");
                }
                DecisionOutcome.of(facts).insufficient("merit_eligibility.missing_facts", missing,
                    "Eligibility can't be decided without: "
                        + String.join(", ", missing.stream().map(all::describeMissing).toList()) + ".");
            })
            .build(),
        new RuleBuilder()
            .name("merit_eligibility.eligible")
            .description("Year >= 2, GPA >= 7.5 and no other university-funded scholarship")
            .priority(2)
            .when(facts -> year(facts) >= MIN_YEAR && gpa(facts) >= MIN_GPA && !conflictingScholarship(facts))
            .then(facts -> DecisionOutcome.of(facts).decide("merit_eligibility.eligible", true,
                "Eligible: year " + year(facts) + " meets the minimum of year " + MIN_YEAR + ", GPA "
                    + DecisionFacts.format(gpa(facts)) + " meets the minimum of " + MIN_GPA + ", and "
                    + (scholarshipsStated(facts)
                        ? "no other university-funded scholarship is held."
                        : "no other university-funded scholarship was mentioned (assumed none).")))
            .build(),
        new RuleBuilder()
            .name("merit_eligibility.not_eligible")
            .description("Any criterion not met")
            .priority(3)
            .when(facts -> true)
            .then(facts -> DecisionOutcome.of(facts).decide("merit_eligibility.not_eligible", false,
                "Not eligible: " + String.join("; ", failedCriteria(facts)) + "."))
            .build());

    @Override
    public String name() {
        return DecisionCatalog.MERIT_ELIGIBILITY;
    }

    @Override
    public DecisionType type() {
        return DecisionType.BOOLEAN;
    }

    @Override
    public List<String> inputs() {
        return List.of(YEAR, GPA, HAS_SPORTS_SCHOLARSHIP, HAS_OTHER_SCHOLARSHIP);
    }

    @Override
    public Rules rules() {
        return rules;
    }

    private static List<String> failedCriteria(Facts facts) {
        List<String> failed = new ArrayList<>();
        if (year(facts) < MIN_YEAR) {
            failed.add("year " + year(facts) + " is below the minimum of year " + MIN_YEAR);
        }
        if (gpa(facts) < MIN_GPA) {
            failed.add("GPA " + DecisionFacts.format(gpa(facts)) + " is below the minimum of " + MIN_GPA);
        }
        if (Boolean.TRUE.equals(facts.get(HAS_SPORTS_SCHOLARSHIP))) {
            failed.add("already holds the Sports Scholarship, and the Merit Scholarship can't be combined "
                + "with another university-funded scholarship");
        }
        if (Boolean.TRUE.equals(facts.get(HAS_OTHER_SCHOLARSHIP))) {
            failed.add("already holds another university-funded scholarship, which can't be combined with "
                + "the Merit Scholarship");
        }
        return failed;
    }

    private static boolean conflictingScholarship(Facts facts) {
        return Boolean.TRUE.equals(facts.get(HAS_SPORTS_SCHOLARSHIP))
            || Boolean.TRUE.equals(facts.get(HAS_OTHER_SCHOLARSHIP));
    }

    private static boolean scholarshipsStated(Facts facts) {
        return hasFact(facts, HAS_SPORTS_SCHOLARSHIP) || hasFact(facts, HAS_OTHER_SCHOLARSHIP);
    }

    private static boolean hasFact(Facts facts, String name) {
        return facts.getFact(name) != null;
    }

    private static int year(Facts facts) {
        Integer year = facts.get(YEAR);
        return year;
    }

    private static double gpa(Facts facts) {
        Double gpa = facts.get(GPA);
        return gpa;
    }
}
