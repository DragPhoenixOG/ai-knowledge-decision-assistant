package com.assistant.decision;

import static com.assistant.decision.DecisionFacts.TOPICS;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.jeasy.rules.api.Facts;
import org.jeasy.rules.api.Rule;
import org.jeasy.rules.api.Rules;
import org.jeasy.rules.core.RuleBuilder;
import org.springframework.stereotype.Component;

/**
 * CHOICE decision {@code policy_category}: picks one of {@link PolicyCategory} from the
 * question's topic keywords, with fixed keyword lists, not an LLM guess.
 *
 * <p>Rules, in priority order (the first that applies decides):
 * <ol>
 *   <li>{@code policy_category.missing_facts}: no topics → INSUFFICIENT_FACTS</li>
 *   <li>{@code policy_category.disciplinary}: misconduct-type topics. Checked first because
 *       a disciplinary matter overrides money or grades (plagiarism on a scholarship essay is
 *       disciplinary)</li>
 *   <li>{@code policy_category.financial}: money: scholarships, fees, refunds, expenses</li>
 *   <li>{@code policy_category.academic}: grades, exams, attendance, courses</li>
 *   <li>{@code policy_category.general}: anything else</li>
 * </ol>
 */
@Component
public class PolicyCategoryRule implements DecisionRule {

    public enum PolicyCategory {
        ACADEMIC,
        FINANCIAL,
        DISCIPLINARY,
        GENERAL
    }

    static final Set<String> DISCIPLINARY_TOPICS = Set.of("misconduct", "plagiarism", "cheating", "discipline",
        "disciplinary", "suspension", "expulsion", "violation", "harassment", "penalty", "sanction", "conduct");
    static final Set<String> FINANCIAL_TOPICS = Set.of("scholarship", "fee", "tuition", "payment", "refund",
        "financial", "aid", "stipend", "bursary", "loan", "expense", "reimbursement", "salary", "cost", "allowance",
        "money", "funding");
    static final Set<String> ACADEMIC_TOPICS = Set.of("gpa", "grade", "exam", "examination", "attendance", "course",
        "credit", "semester", "enrollment", "enrolment", "graduation", "transcript", "academic", "lecture",
        "assignment", "degree", "module", "calendar", "term");

    private final Rules rules = new Rules(
        new RuleBuilder()
            .name("policy_category.missing_facts")
            .description("Topic keywords are needed")
            .priority(1)
            .when(facts -> facts.getFact(TOPICS) == null)
            .then(facts -> DecisionOutcome.of(facts).insufficient("policy_category.missing_facts", List.of("topics"),
                "No topic keywords were identified in the question."))
            .build(),
        categoryRule(PolicyCategory.DISCIPLINARY, DISCIPLINARY_TOPICS, 2),
        categoryRule(PolicyCategory.FINANCIAL, FINANCIAL_TOPICS, 3),
        categoryRule(PolicyCategory.ACADEMIC, ACADEMIC_TOPICS, 4),
        new RuleBuilder()
            .name("policy_category.general")
            .description("No category keyword matched")
            .priority(5)
            .when(facts -> true)
            .then(facts -> DecisionOutcome.of(facts).decide("policy_category.general", PolicyCategory.GENERAL.name(),
                "No academic, financial or disciplinary topic among " + topics(facts) + "."))
            .build());

    @Override
    public String name() {
        return DecisionCatalog.POLICY_CATEGORY;
    }

    @Override
    public DecisionType type() {
        return DecisionType.CHOICE;
    }

    @Override
    public List<String> inputs() {
        return List.of(TOPICS);
    }

    @Override
    public Rules rules() {
        return rules;
    }

    private static Rule categoryRule(PolicyCategory category, Set<String> keywords, int priority) {
        String name = "policy_category." + category.name().toLowerCase(Locale.ROOT);
        return new RuleBuilder()
            .name(name)
            .description(category + " if a topic matches " + keywords.size() + " keywords")
            .priority(priority)
            .when(facts -> firstMatch(facts, keywords).isPresent())
            .then(facts -> DecisionOutcome.of(facts).decide(name, category.name(),
                "Topic '" + firstMatch(facts, keywords).orElseThrow() + "' falls under " + category + " policies."))
            .build();
    }

    /** First topic word in the keyword list; plurals are matched by their singular ("fees" → "fee"). */
    private static Optional<String> firstMatch(Facts facts, Set<String> keywords) {
        for (String word : words(facts)) {
            if (keywords.contains(word) || (word.endsWith("s") && keywords.contains(word.substring(0, word.length() - 1)))) {
                return Optional.of(word);
            }
        }
        return Optional.empty();
    }

    private static Set<String> words(Facts facts) {
        Set<String> words = new LinkedHashSet<>();
        for (String topic : topics(facts)) {
            for (String word : topic.split("[^a-z]+")) {
                if (!word.isEmpty()) {
                    words.add(word);
                }
            }
        }
        return words;
    }

    private static List<String> topics(Facts facts) {
        List<String> topics = facts.get(TOPICS);
        return topics;
    }
}
