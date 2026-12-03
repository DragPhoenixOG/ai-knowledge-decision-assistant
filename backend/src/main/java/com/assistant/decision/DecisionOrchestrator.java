package com.assistant.decision;

import com.assistant.llm.Decomposition;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.jeasy.rules.api.Facts;
import org.jeasy.rules.api.Rule;
import org.jeasy.rules.api.RuleListener;
import org.jeasy.rules.api.RulesEngineParameters;
import org.jeasy.rules.core.DefaultRulesEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * Runs the System 1 decisions a decomposition asks for, <b>in parallel</b>, and collects
 * their results.
 *
 * <p>The three catalog decisions are independent: each reads only the visitor's facts, never
 * another decision's output. So each runs as its own {@link CompletableFuture} on a dedicated
 * thread pool, with its own Easy Rules {@link Facts}, and the orchestrator waits for all of
 * them. A rule that throws or hangs becomes an ERROR result for that decision only; the
 * others still return. No LLM is involved: this class has no dependency that could call one.
 */
@Component
public class DecisionOrchestrator implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(DecisionOrchestrator.class);

    /** Rules are microsecond-scale; this only guards against a bug that hangs one. */
    static final long RULE_TIMEOUT_MS = 2_000;

    private final Map<String, DecisionRule> decisions;
    private final DefaultRulesEngine engine;
    private final ExecutorService executor;

    public DecisionOrchestrator(List<DecisionRule> decisionRules) {
        this.decisions = decisionRules.stream()
            .collect(Collectors.toMap(DecisionRule::name, r -> r, (a, b) -> {
                throw new IllegalStateException("Two rules named " + a.name());
            }, LinkedHashMap::new));
        Set<String> catalog = DecisionCatalog.names();
        if (!decisions.keySet().equals(catalog)) {
            throw new IllegalStateException("Decision rules " + decisions.keySet()
                + " don't match the decision catalog " + catalog);
        }

        // Fire only the first applicable rule (by priority), and stop if a rule's action fails.
        this.engine = new DefaultRulesEngine(new RulesEngineParameters()
            .skipOnFirstAppliedRule(true)
            .skipOnFirstFailedRule(true));
        this.engine.registerRuleListener(new FailureRecorder());

        AtomicInteger threadNumber = new AtomicInteger();
        ThreadFactory threads = runnable -> {
            Thread thread = new Thread(runnable, "decision-" + threadNumber.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        this.executor = Executors.newFixedThreadPool(Math.max(2, decisions.size()), threads);
    }

    /** Results in the order the decomposition requested them; empty if none were requested. */
    public List<DecisionResult> run(Decomposition decomposition) {
        if (!decomposition.needsDecisions()) {
            return List.of();
        }
        DecisionFacts facts = DecisionFacts.from(decomposition.facts());
        long started = System.nanoTime();

        List<CompletableFuture<DecisionResult>> futures = decomposition.decisions().stream()
            .map(decisions::get)
            .filter(Objects::nonNull)
            .map(decision -> CompletableFuture.supplyAsync(() -> evaluate(decision, facts), executor)
                .completeOnTimeout(error(decision, facts, "The rule timed out."), RULE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .exceptionally(e -> {
                    log.error("Decision {} failed", decision.name(), e);
                    return error(decision, facts, "The rule could not be evaluated.");
                }))
            .toList();
        List<DecisionResult> results = futures.stream().map(CompletableFuture::join).toList();

        log.info("System 1: {} decision(s) in {} ms: {}", results.size(),
            String.format("%.2f", (System.nanoTime() - started) / 1e6),
            results.stream().map(r -> r.name() + "=" + (r.status() == DecisionResult.Status.DECIDED ? r.value() : r.status()))
                .collect(Collectors.joining(", ")));
        return results;
    }

    /** One decision: fresh Facts, fire its rules, read the outcome. */
    DecisionResult evaluate(DecisionRule decision, DecisionFacts facts) {
        Facts engineFacts = facts.toFacts();
        DecisionOutcome outcome = new DecisionOutcome();
        engineFacts.put(DecisionOutcome.FACT, outcome);
        engine.fire(decision.rules(), engineFacts);
        DecisionResult result = outcome.toResult(decision, facts.select(decision.inputs()));
        if (result.status() == DecisionResult.Status.ERROR) {
            log.error("Decision {} ended in error: {}", decision.name(), result.reason());
        }
        return result;
    }

    private static DecisionResult error(DecisionRule decision, DecisionFacts facts, String reason) {
        return new DecisionResult(decision.name(), decision.type(), DecisionResult.Status.ERROR, null, reason,
            facts.select(decision.inputs()), List.of(), null);
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
    }

    /** Easy Rules logs rule exceptions and carries on; this turns them into an ERROR outcome. */
    private static final class FailureRecorder implements RuleListener {

        @Override
        public void onEvaluationError(Rule rule, Facts facts, Exception exception) {
            log.error("Condition of rule {} threw", rule.getName(), exception);
            DecisionOutcome.of(facts).fail(rule.getName(), exception);
        }

        @Override
        public void onFailure(Rule rule, Facts facts, Exception exception) {
            log.error("Action of rule {} threw", rule.getName(), exception);
            DecisionOutcome.of(facts).fail(rule.getName(), exception);
        }
    }
}
