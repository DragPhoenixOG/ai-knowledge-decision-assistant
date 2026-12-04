package com.assistant.knowledgebase;

/**
 * Turns text into a {@value Chunk#EMBEDDING_DIMENSIONS}-dimensional vector. Used for both
 * document chunks (at upload) and visitor questions (at retrieval), so both live in the
 * same vector space. The production implementation is {@link BedrockEmbeddingClient}.
 */
public interface EmbeddingClient {

    /**
     * Embeds a document chunk.
     *
     * @throws EmbeddingException if the embedding service fails or returns an unusable result
     */
    Embedding embed(String text);

    /**
     * Embeds a visitor's question. Models that embed queries and documents differently
     * (Cohere's {@code input_type}) override this; for the others it is the same as {@link #embed}.
     *
     * @throws EmbeddingException if the embedding service fails or returns an unusable result
     */
    default Embedding embedQuery(String text) {
        return embed(text);
    }

    /**
     * The hybrid score below which a question counts as not covered by the knowledge base, when
     * RETRIEVAL_MIN_SCORE isn't set. Models differ in how similar unrelated text looks to them.
     */
    default double defaultMinScore() {
        return 0.20;
    }

    /** @param inputTokens tokens the model counted in the input; 0 if unknown */
    record Embedding(float[] vector, int inputTokens) {
    }
}
