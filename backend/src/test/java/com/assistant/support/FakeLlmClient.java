package com.assistant.support;

import com.assistant.decision.DecisionCatalog;
import com.assistant.decision.DecisionResult;
import com.assistant.knowledgebase.RetrievedChunk;
import com.assistant.llm.ConversationTurn;
import com.assistant.llm.Decomposition;
import com.assistant.llm.LlmClient;
import com.assistant.llm.LlmException;
import com.assistant.llm.QuestionType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TEST ONLY. A deterministic, offline stand-in for Claude, so the pipeline can run without
 * AWS. {@link #understand} pulls facts out of the question with regular expressions;
 * {@link #generateAnswer} quotes the best chunk with its citation and lists the decision
 * results. It is not a model, and its answers are canned, but its inputs and outputs have
 * the real shapes. Thread-safe: the pipeline makes the two calls from different threads.
 */
public class FakeLlmClient implements LlmClient {

    private static final Pattern YEAR = Pattern.compile("\\b([1-6])(?:st|nd|rd|th)[- ]year\\b|\\byear ([1-6])\\b");
    private static final Pattern GPA = Pattern.compile("\\bgpa(?: of| is)?\\s*(\\d+(?:\\.\\d+)?)(?:\\s*(?:/|out of)\\s*(\\d+))?");
    private static final Pattern ACTIVITIES = Pattern.compile("\\b(\\d+) (?:extracurricular|clubs?|societies|activities)");
    private static final Pattern NEGATED_SPORTS = Pattern.compile("(?:no|not|don't|do not|without)[^.]{0,30}sports scholarship");
    private static final Set<String> TOPIC_WORDS = Set.of("scholarship", "gpa", "attendance", "exam", "fee", "fees",
        "tuition", "leave", "expense", "remote", "misconduct", "penalty", "plagiarism", "appeal", "refund", "course",
        "grade", "harassment", "allergy", "complaint", "sourcing");

    /** How an answer written without decisions starts. */
    public static final String PLAIN_ANSWER_PREFIX = "[Offline test answer] ";
    /** How an answer written with decision results starts. */
    public static final String DECISIONS_ANSWER_PREFIX = "[Offline test answer from the decisions] ";

    private final AtomicInteger understandCalls = new AtomicInteger();
    private final AtomicInteger answerCalls = new AtomicInteger();
    private final AtomicBoolean failing = new AtomicBoolean();
    private final AtomicBoolean failingAnswers = new AtomicBoolean();
    private final AtomicReference<String> cannedAnswer = new AtomicReference<>();
    private final AtomicBoolean understandWaitsForAnswer = new AtomicBoolean();
    private final AtomicReference<CountDownLatch> answerStarted = new AtomicReference<>(new CountDownLatch(1));
    private final AtomicBoolean answerStartedDuringUnderstand = new AtomicBoolean();
    private final List<List<String>> answerDecisions = new CopyOnWriteArrayList<>();
    private final AtomicReference<Duration> pausePerPiece = new AtomicReference<>(Duration.ZERO);
    private final AtomicReference<Decomposition> lastDecomposition = new AtomicReference<>();
    private final List<RetrievedChunk> contextSeen = new CopyOnWriteArrayList<>();
    private final AtomicReference<List<ConversationTurn>> lastHistory = new AtomicReference<>(List.of());

    @Override
    public Decomposition understand(String question, List<ConversationTurn> history, List<RetrievedChunk> context) {
        understandCalls.incrementAndGet();
        contextSeen.addAll(context);
        lastHistory.set(List.copyOf(history));
        failIfAsked();
        if (understandWaitsForAnswer.get()) {
            awaitAnswerStart();
        }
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
            : q.matches(".*\\b(policy|rules?|allowed|penalty)\\b.*") ? QuestionType.POLICY
            : QuestionType.DIRECT_INFO;
        if (type == QuestionType.POLICY) {
            // As the catalog tells the real model: "Request it for policy questions and eligibility questions."
            decisions.add(DecisionCatalog.POLICY_CATEGORY);
        }

        Decomposition result = new Decomposition(type, "Fake intent: " + question, Map.copyOf(facts),
            List.copyOf(decisions), false, null);
        lastDecomposition.set(result);
        return result;
    }

    @Override
    public String generateAnswer(String question, List<ConversationTurn> history, List<DecisionResult> decisions,
                                 List<RetrievedChunk> context) {
        answerCalls.incrementAndGet();
        answerDecisions.add(decisions.stream().map(DecisionResult::name).toList());
        answerStarted.get().countDown();
        contextSeen.addAll(context);
        failIfAsked();
        if (failingAnswers.get()) {
            throw new LlmException("Simulated failure of the answer call");
        }
        String canned = cannedAnswer.get();
        if (canned != null) {
            return canned;
        }
        if (context.isEmpty()) {
            return NOT_IN_KNOWLEDGE_BASE;
        }
        RetrievedChunk best = context.get(0);
        // Answers written with decisions say so, so a test can tell them from one written without.
        StringBuilder answer = new StringBuilder(decisions.isEmpty() ? PLAIN_ANSWER_PREFIX : DECISIONS_ANSWER_PREFIX)
            .append(bestSentence(question, best.text())).append(" (").append(best.citation()).append(")");
        for (DecisionResult decision : decisions) {
            answer.append("\n- ").append(decision.name()).append(": ")
                .append(decision.status() == DecisionResult.Status.DECIDED ? decision.value() : decision.status())
                .append(" (").append(decision.reason()).append(")");
        }
        return answer.toString();
    }

    /**
     * The answer {@link #generateAnswer} gives, handed over word by word, with
     * {@link #streamSlowly a pause} before each word if one is set. Cancelling the call (an
     * interrupt) stops it, as with a real model.
     */
    @Override
    public String streamAnswer(String question, List<ConversationTurn> history, List<DecisionResult> decisions,
                               List<RetrievedChunk> context, Consumer<String> onText) {
        String answer = generateAnswer(question, history, decisions, context);
        for (String piece : answer.split("(?<=\\s)")) {
            Duration pause = pausePerPiece.get();
            if (!pause.isZero()) {
                try {
                    Thread.sleep(pause);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new LlmException("Answer cancelled");
                }
            }
            onText.accept(piece);
        }
        return answer;
    }

    /**
     * The sentence of the excerpt that shares the most words with the question; the first one
     * wins a tie. Sentences under 25 characters (headings such as "Attendance Policy.") are skipped.
     */
    private static String bestSentence(String question, String text) {
        Set<String> questionWords = words(question);
        String[] sentences = text.strip().split("(?<=[.!?])\\s+");
        String best = null;
        long bestOverlap = -1;
        for (String sentence : sentences) {
            if (sentence.length() < 25) {
                continue;
            }
            long overlap = words(sentence).stream().filter(questionWords::contains).count();
            if (overlap > bestOverlap) {
                best = sentence;
                bestOverlap = overlap;
            }
        }
        return best != null ? best : sentences[0];
    }

    private static Set<String> words(String text) {
        Set<String> words = new HashSet<>();
        for (String word : text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (word.length() > 3) {
                words.add(word);
            }
        }
        return words;
    }

    /** Holds call #1 until an answer call has started: only possible if they run at the same time. */
    private void awaitAnswerStart() {
        try {
            answerStartedDuringUnderstand.set(answerStarted.get().await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void failIfAsked() {
        if (failing.get()) {
            throw new LlmException("Simulated Bedrock LLM outage");
        }
    }

    public void setFailing(boolean failing) {
        this.failing.set(failing);
    }

    /**
     * Every {@link #generateAnswer} returns this text verbatim until {@link #reset}. (Not just the
     * next one: the pipeline may start an answer early and then discard it.)
     */
    public void answerWith(String answer) {
        cannedAnswer.set(answer);
    }

    /** Streamed answers pause this long before each word, like a model writing. */
    public void streamSlowly(Duration perWord) {
        pausePerPiece.set(perWord);
    }

    /** Only the answer call fails; call #1 still works. */
    public void setFailingAnswers(boolean failing) {
        failingAnswers.set(failing);
    }

    /**
     * Makes {@link #understand} wait up to 5 s for an answer call to start. If the pipeline ran the
     * calls one after the other, it would wait in vain; see {@link #answerStartedDuringUnderstand}.
     */
    public void understandWaitsForAnswer() {
        understandWaitsForAnswer.set(true);
    }

    public boolean answerStartedDuringUnderstand() {
        return answerStartedDuringUnderstand.get();
    }

    /** The decision names passed to each answer call so far, in call order. */
    public List<List<String>> answerDecisions() {
        return List.copyOf(answerDecisions);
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

    /** The earlier turns passed with the last question. */
    public List<ConversationTurn> lastHistory() {
        return lastHistory.get();
    }

    /** Every document excerpt passed to either call since the last {@link #reset}. */
    public List<RetrievedChunk> contextSeen() {
        return List.copyOf(contextSeen);
    }

    public void reset() {
        understandCalls.set(0);
        answerCalls.set(0);
        failing.set(false);
        failingAnswers.set(false);
        cannedAnswer.set(null);
        understandWaitsForAnswer.set(false);
        answerStarted.set(new CountDownLatch(1));
        answerStartedDuringUnderstand.set(false);
        answerDecisions.clear();
        pausePerPiece.set(Duration.ZERO);
        lastDecomposition.set(null);
        contextSeen.clear();
        lastHistory.set(List.of());
    }
}
