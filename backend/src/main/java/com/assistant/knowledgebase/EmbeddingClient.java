package com.assistant.knowledgebase;

/**
 * Turns text into a {@value Chunk#EMBEDDING_DIMENSIONS}-dimensional vector. Used for both
 * document chunks (at upload) and visitor questions (at retrieval), so both live in the
 * same vector space. The production implementation is {@link BedrockEmbeddingClient}.
 */
public interface EmbeddingClient {

    /**
     * @throws EmbeddingException if the embedding service fails or returns an unusable result
     */
    Embedding embed(String text);

    /** @param inputTokens tokens the model counted in the input; 0 if unknown */
    record Embedding(float[] vector, int inputTokens) {
    }
}
