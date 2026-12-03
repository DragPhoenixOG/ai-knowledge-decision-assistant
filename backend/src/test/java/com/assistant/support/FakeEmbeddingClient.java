package com.assistant.support;

import com.assistant.knowledgebase.Chunk;
import com.assistant.knowledgebase.EmbeddingClient;
import com.assistant.knowledgebase.EmbeddingException;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * TEST ONLY. A deterministic, offline stand-in for Titan: a hashed bag-of-words vector
 * (each word adds weight to one of 1024 dimensions), normalised to unit length. Texts that
 * share words get similar vectors, which is enough to exercise ingestion and retrieval
 * without calling Bedrock. Can simulate an outage with {@link #setFailing(boolean)}.
 */
public class FakeEmbeddingClient implements EmbeddingClient {

    private static final Set<String> STOP_WORDS = Set.of(
        "a", "an", "and", "are", "as", "at", "be", "by", "for", "from", "has", "have", "i", "in", "is",
        "it", "of", "on", "or", "that", "the", "this", "to", "was", "what", "with", "do", "does", "my");

    private final AtomicBoolean failing = new AtomicBoolean();
    private final AtomicInteger calls = new AtomicInteger();

    @Override
    public Embedding embed(String text) {
        calls.incrementAndGet();
        if (failing.get()) {
            throw new EmbeddingException("Simulated Bedrock outage");
        }
        float[] vector = new float[Chunk.EMBEDDING_DIMENSIONS];
        for (String word : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (!word.isEmpty() && !STOP_WORDS.contains(word)) {
                vector[Math.floorMod(word.hashCode(), vector.length)] += 1f;
            }
        }
        double norm = 0;
        for (float v : vector) {
            norm += v * v;
        }
        if (norm == 0) {
            vector[0] = 1f;
            norm = 1;
        }
        float scale = (float) (1 / Math.sqrt(norm));
        for (int i = 0; i < vector.length; i++) {
            vector[i] *= scale;
        }
        return new Embedding(vector, 0);
    }

    public void setFailing(boolean failing) {
        this.failing.set(failing);
    }

    public int calls() {
        return calls.get();
    }
}
