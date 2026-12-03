package com.assistant.knowledgebase;

import java.util.List;

/**
 * Outcome of a knowledge-base search.
 *
 * @param candidates the top-k chunks by hybrid score, best first (kept even when not relevant,
 *                   for debugging and the qa log)
 * @param relevant   whether the best chunk reached the minimum score; if not, the question is
 *                   treated as not covered by the knowledge base
 */
public record RetrievalResult(List<RetrievedChunk> candidates, boolean relevant, double topScore, double minScore) {

    /** The chunks to answer from: the candidates if relevant, otherwise none. */
    public List<RetrievedChunk> relevantChunks() {
        return relevant ? candidates : List.of();
    }
}
