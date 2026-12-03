package com.assistant.llm;

import com.assistant.decision.DecisionResult;
import com.assistant.knowledgebase.RetrievedChunk;
import java.util.List;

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
     * @throws LlmException if the model can't be reached
     */
    Decomposition understand(String question, List<RetrievedChunk> context);

    /**
     * LLM call #2: a grounded answer from the retrieved chunks and decision results, citing
     * sources as {@code DocumentName.pdf — Page N}; or {@link #NOT_IN_KNOWLEDGE_BASE}.
     *
     * @throws LlmException if the model can't be reached
     */
    String generateAnswer(String question, Decomposition decomposition, List<DecisionResult> decisions,
                          List<RetrievedChunk> context);
}
