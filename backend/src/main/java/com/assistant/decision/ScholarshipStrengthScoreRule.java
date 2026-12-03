package com.assistant.decision;

import static com.assistant.decision.DecisionFacts.EXTRACURRICULAR_ACTIVITIES;
import static com.assistant.decision.DecisionFacts.GPA;
import static com.assistant.decision.DecisionFacts.HAS_SPORTS_SCHOLARSHIP;
import static com.assistant.decision.DecisionFacts.YEAR;

import java.util.ArrayList;
import java.util.List;
import org.jeasy.rules.api.Facts;
import org.jeasy.rules.api.Rules;
import org.jeasy.rules.core.RuleBuilder;
import org.springframework.stereotype.Component;

/**
 * SCORE decision {@code scholarship_strength}: 0–100, how strongly the visitor's profile
 * supports a scholarship application, as a weighted sum of three sub-scores:
 *
 * <pre>
 *   GPA              50%   gpa / 10
 *   year of study    20%   min(year, 4) / 4
 *   extracurricular  30%   min(activities, 3) / 3
 * </pre>
 *
 * 75+ is "strong", 50–74 "moderate", below 50 "weak". Activities not mentioned count as 0,
 * except that a Sports Scholarship counts as one activity (it means competing for the
 * university). This is a strength indicator, not the eligibility decision.
 *
 * <p>Rules: {@code scholarship_strength.missing_facts} (GPA or year not stated →
 * INSUFFICIENT_FACTS), then {@code scholarship_strength.score}.
 */
@Component
public class ScholarshipStrengthScoreRule implements DecisionRule {

    public static final double GPA_WEIGHT = 0.50;
    public static final double YEAR_WEIGHT = 0.20;
    public static final double EXTRACURRICULAR_WEIGHT = 0.30;
    /** Year of study that earns the full year sub-score. */
    public static final int FULL_MARKS_YEAR = 4;
    /** Number of activities that earns the full extracurricular sub-score. */
    public static final int FULL_MARKS_ACTIVITIES = 3;
    public static final int STRONG_FROM = 75;
    public static final int MODERATE_FROM = 50;

    private final Rules rules = new Rules(
        new RuleBuilder()
            .name("scholarship_strength.missing_facts")
            .description("GPA and year of study are both needed")
            .priority(1)
            .when(facts -> facts.getFact(GPA) == null || facts.getFact(YEAR) == null)
            .then(facts -> {
                DecisionFacts all = facts.get(DecisionFacts.SELF);
                List<String> missing = new ArrayList<>();
                if (facts.getFact(GPA) == null) {
                    missing.add("gpa");
                }
                if (facts.getFact(YEAR) == null) {
                    missing.add("year");
                }
                DecisionOutcome.of(facts).insufficient("scholarship_strength.missing_facts", missing,
                    "The strength score can't be computed without: "
                        + String.join(", ", missing.stream().map(all::describeMissing).toList()) + ".");
            })
            .build(),
        new RuleBuilder()
            .name("scholarship_strength.score")
            .description("Weighted sum: GPA 50%, year 20%, extracurricular 30%")
            .priority(2)
            .when(facts -> true)
            .then(ScholarshipStrengthScoreRule::score)
            .build());

    @Override
    public String name() {
        return DecisionCatalog.SCHOLARSHIP_STRENGTH;
    }

    @Override
    public DecisionType type() {
        return DecisionType.SCORE;
    }

    @Override
    public List<String> inputs() {
        return List.of(GPA, YEAR, EXTRACURRICULAR_ACTIVITIES, HAS_SPORTS_SCHOLARSHIP);
    }

    @Override
    public Rules rules() {
        return rules;
    }

    private static void score(Facts facts) {
        double gpa = facts.<Double>get(GPA);
        int year = facts.<Integer>get(YEAR);
        Integer stated = facts.get(EXTRACURRICULAR_ACTIVITIES);
        boolean sports = Boolean.TRUE.equals(facts.get(HAS_SPORTS_SCHOLARSHIP));
        int activities = stated != null ? stated : (sports ? 1 : 0);

        double gpaPoints = 100 * GPA_WEIGHT * Math.min(gpa / DecisionFacts.POLICY_GPA_SCALE, 1.0);
        double yearPoints = 100 * YEAR_WEIGHT * Math.min(year, FULL_MARKS_YEAR) / FULL_MARKS_YEAR;
        double activityPoints = 100 * EXTRACURRICULAR_WEIGHT
            * Math.min(activities, FULL_MARKS_ACTIVITIES) / FULL_MARKS_ACTIVITIES;
        int score = (int) Math.round(gpaPoints + yearPoints + activityPoints);
        String band = score >= STRONG_FROM ? "strong" : score >= MODERATE_FROM ? "moderate" : "weak";

        String activityNote = stated != null ? activities + " extracurricular activit" + (activities == 1 ? "y" : "ies")
            : sports ? "1 extracurricular activity (the Sports Scholarship; no others mentioned)"
            : "no extracurricular activities mentioned";
        DecisionOutcome.of(facts).decide("scholarship_strength.score", score,
            score + "/100 (" + band + "): GPA " + DecisionFacts.format(gpa) + "/10 gives "
                + points(gpaPoints) + " of 50 points; year " + year + " gives " + points(yearPoints)
                + " of 20; " + activityNote + " gives " + points(activityPoints) + " of 30.");
    }

    private static String points(double value) {
        return DecisionFacts.format(Math.round(value * 10) / 10.0);
    }
}
