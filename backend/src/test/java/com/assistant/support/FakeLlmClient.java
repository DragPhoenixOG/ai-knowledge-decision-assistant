package com.assistant.support;

import com.assistant.decision.DecisionCatalog;
import com.assistant.decision.DecisionResult;
import com.assistant.knowledgebase.RetrievedChunk;
import com.assistant.llm.Decomposition;
import com.assistant.llm.LlmClient;
import com.assistant.llm.LlmException;
import com.assistant.llm.QuestionType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TEST ONLY. A deterministic, offline stand-in for Claude, so the pipeline can run without
 * AWS. {@link #understand} pulls facts out of the question with regular expressions;
 * {@link #generateAnswer} quotes the best chunk with its citation and lists the decision
 * results. It is not a model, and its answers are canned, but its inputs and outputs have
 * the real shapes.
 */
public class FakeLlmClient implements LlmClient {

    private static final Pattern YEAR = Pattern.compile("\\b([1-6])(?:st|nd|rd|th)[- ]year\\b|\\byear ([1-6])\\b");
    private static final Pattern GPA = Pattern.compile("\\bgpa(?: of| is)?\\s*(\\d+(?:\\.\\d+)?)(?:\\s*(?:/|out of)\\s*(\\d+))?");
    private static final Pattern ACTIVITIES = Pattern.compile("\\b(\\d+) (?:extracurricular|clubs?|societies|activities)");
    private static final Pattern NEGATED_SPORTS = Pattern.compile("(?:no|not|don't|do not|without)[^.]{0,30}sports scholarship");
    private static final Set<String> TOPIC_WORDS = Set.of("scholarship", "gpa", "attendance", "exam", "fee", "fees",
        "tuition", "leave", "expense", "remote", "misconduct", "plagiarism", "appeal", "refund", "course", "grade");

    private final AtomicInteger understandCalls = new AtomicInteger();
    private final AtomicInteger answerCalls = new AtomicInteger();
    private final AtomicBoolean failing = new AtomicBoolean();
    private final AtomicReference<String> nextAnswer = new AtomicReference<>();
    private final AtomicReference<Decomposition> lastDecomposition = new AtomicReference<>();
    private final List<RetrievedChunk> contextSeen = new CopyOnWriteArrayList<>();

    @Override
    public Decomposition understand(String question, List<RetrievedChunk> context) {
        understandCalls.incrementAndGet();
        contextSeen.addAll(context);
        failIfAsked();
        String q = question.toLowerCase(Locale.ROOT);

        Map<String, Object> facts = new LinkedHashMap<>();
        Matcher year = YEAR.matcher(q);
        if (year.find()) {
            facts.put("year", Long.parseLong(year.group(1) != null ? year.group(1) : year.group(2)));
        }
        Matcher gpa = GPA.matcher(q);
        if (gpa.find()) {
            facts.put("gpa", Double.parseDouble(gpa.group(1)));
            if (gpa.group(2) != null) {
                facts.put("gpa_scale", Double.parseDouble(gpa.group(2)));
            }
        }
        if (q.contains("sports scholarship")) {
            facts.put("has_sports_scholarship", !NEGATED_SPORTS.matcher(q).find());
        }
        Matcher activities = ACTIVITIES.matcher(q);
        if (activities.find()) {
            facts.put("extracurricular_activities", Long.parseLong(activities.group(1)));
        }
        List<String> topics = new ArrayList<>();
        for (String word : q.split("[^a-z]+")) {
            if (TOPIC_WORDS.contains(word) && !topics.contains(word)) {
                topics.add(word);
            }
        }
        if (!topics.isEmpty()) {
            facts.put("topics", List.copyOf(topics));
        }

        List<String> decisions = new ArrayList<>();
        boolean eligibility = q.matches(".*\\b(eligible|qualify)\\b.*") && q.contains("scholarship");
        if (eligibility) {
            decisions.add(DecisionCatalog.MERIT_ELIGIBILITY);
            decisions.add(DecisionCatalog.POLICY_CATEGORY);
        }
        if (q.matches(".*\\b(chances?|how strong|strength|likely)\\b.*")) {
            decisions.add(DecisionCatalog.SCHOLARSHIP_STRENGTH);
        }

        QuestionType type = eligibility || !decisions.isEmpty() ? QuestionType.MULTI_CONDITION_DECISION
            : q.matches(".*\\b(difference|compare|versus|vs)\\b.*") ? QuestionType.COMPARISON
            : q.matches(".*\\b(how do i|how to|how can i|apply)\\b.*") ? QuestionType.PROCEDURAL
            : q.matches(".*\\b(policy|rules?|allowed)\\b.*") ? QuestionType.POLICY
            : QuestionType.DIRECT_INFO;

        Decomposition result = new Decomposition(type, "Fake intent: " + question, Map.copyOf(facts),
            List.copyOf(decisions), false, null);
        lastDecomposition.set(result);
        return result;
    }

    @Override
    public String generateAnswer(String question, Decomposition decomposition, List<DecisionResult> decisions,
                                 List<RetrievedChunk> context) {
        answerCalls.incrementAndGet();
        contextSeen.addAll(context);
        failIfAsked();
        String canned = nextAnswer.getAndSet(null);
        if (canned != null) {
            return canned;
        }
        if (context.isEmpty()) {
            return NOT_IN_KNOWLEDGE_BASE;
        }
        RetrievedChunk best = context.get(0);
        // First real sentence, skipping headings such as "Attendance Policy."
        String[] sentences = best.text().strip().split("(?<=[.!?])\\s+");
        String firstSentence = Arrays.stream(sentences).filter(s -> s.length() >= 25).findFirst()
            .orElse(sentences[0]);
        StringBuilder answer = new StringBuilder("[Offline test answer] ")
            .append(firstSentence).append(" (").append(best.citation()).append(")");
        for (DecisionResult decision : decisions) {
            answer.append("\n- ").append(decision.name()).append(": ")
                .append(decision.status() == DecisionResult.Status.DECIDED ? decision.value() : decision.status())
                .append(" (").append(decision.reason()).append(")");
        }
        return answer.toString();
    }

    private void failIfAsked() {
        if (failing.get()) {
            throw new LlmException("Simulated Bedrock LLM outage");
        }
    }

    public void setFailing(boolean failing) {
        this.failing.set(failing);
    }

    /** The next {@link #generateAnswer} returns this text verbatim. */
    public void answerNextWith(String answer) {
        nextAnswer.set(answer);
    }

    public int understandCalls() {
        return understandCalls.get();
    }

    public int answerCalls() {
        return answerCalls.get();
    }

    public Decomposition lastDecomposition() {
        return lastDecomposition.get();
    }

    /** Every document excerpt passed to either call since the last {@link #reset}. */
    public List<RetrievedChunk> contextSeen() {
        return List.copyOf(contextSeen);
    }

    public void reset() {
        understandCalls.set(0);
        answerCalls.set(0);
        failing.set(false);
        nextAnswer.set(null);
        lastDecomposition.set(null);
        contextSeen.clear();
    }
}
