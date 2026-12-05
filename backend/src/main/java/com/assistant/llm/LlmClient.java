package com.assistant.llm;

import com.assistant.decision.DecisionResult;
import com.assistant.knowledgebase.RetrievedChunk;
import java.util.List;
import java.util.function.Consumer;

/**
 * The two LLM calls in the question pipeline. Everything an LLM does goes through this
 * interface; the System 1 decisions in between are computed without it.
 */
public interface LlmClient {

    /**
     * What {@link #generateAnswer} returns, exactly, when the documents don't contain the
     * answer (or the model declines). The pipeline then gives the standard "not in the
     * knowledge base" response.
     */
    String NOT_IN_KNOWLEDGE_BASE = "NOT_IN_KNOWLEDGE_BASE";

    /**
     * LLM call #1: classify the question, extract the visitor's stated facts, and name the
     * structured decisions (from the decision catalog) it calls for. Never throws on bad
     * model output: falls back to a direct-info decomposition instead.
     *
     * @param history the visitor's earlier turns in this chat, oldest first; empty for a first
     *                question. Lets the model read a follow-up such as "what do they do?".
     * @throws LlmException if the model can't be reached
     */
    Decomposition understand(String question, List<ConversationTurn> history, List<RetrievedChunk> context);

    /** {@link #understand(String, List, List)} for a question without earlier turns. */
    default Decomposition understand(String question, List<RetrievedChunk> context) {
        return understand(question, List.of(), context);
    }

    /**
     * LLM call #2: a grounded answer from the retrieved chunks and decision results, citing
     * sources as {@code DocumentName.pdf — Page N}; or {@link #NOT_IN_KNOWLEDGE_BASE}.
     *
     * <p>It depends on call #1 only through {@code decisions}. A question that needs no
     * decision gets the same prompt whether or not call #1 has run, which lets the pipeline
     * start both calls at once.
     *
     * @param history   the visitor's earlier turns, used only to understand the question
     * @param decisions the System 1 results; empty when no decision was needed
     * @throws LlmException if the model can't be reached
     */
    String generateAnswer(String question, List<ConversationTurn> history, List<DecisionResult> decisions,
                          List<RetrievedChunk> context);

    /** {@link #generateAnswer(String, List, List, List)} without earlier turns. */
    default String generateAnswer(String question, List<DecisionResult> decisions, List<RetrievedChunk> context) {
        return generateAnswer(question, List.of(), decisions, context);
    }

    /**
     * {@link #generateAnswer} that also hands each piece of the answer to {@code onText} as the
     * model writes it, so the visitor can read it while it is being written. The pieces are the
     * model's raw text: they may hold {@link #NOT_IN_KNOWLEDGE_BASE} or citation labels, which the
     * caller deals with. The return value is exactly what {@link #generateAnswer} returns.
     *
     * <p>A client that can't stream hands over the whole answer at once (this default).
     *
     * @param onText called from any thread, in order, once per piece
     */
    default String streamAnswer(String question, List<ConversationTurn> history, List<DecisionResult> decisions,
                                List<RetrievedChunk> context, Consumer<String> onText) {
        String answer = generateAnswer(question, history, decisions, context);
        onText.accept(answer);
        return answer;
    }
}
