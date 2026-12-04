package com.assistant.knowledgebase;

import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.bgesmallenv15q.BgeSmallEnV15QuantizedEmbeddingModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Embeddings from a small model that runs inside the backend ({@code EMBEDDING_PROVIDER=local}):
 * BGE small en v1.5, quantized, through ONNX Runtime. Free, needs no AWS account and sends no
 * text anywhere. Meant for accounts that can't call Bedrock's embedding models (e.g. the AWS
 * Free plan); Titan through Bedrock remains the default.
 *
 * <p>The model returns 384 dimensions, normalised to unit length. They are padded with zeros
 * to the {@value Chunk#EMBEDDING_DIMENSIONS} of the {@code vector(1024)} column. Zero padding
 * changes neither a vector's length nor the dot product of two padded vectors, so cosine
 * similarity, the only comparison the retrieval SQL makes, is exactly that of the 384-dimension
 * vectors, and no schema change is needed. As with any change of model, documents embedded
 * with another model must be re-uploaded.
 *
 * <p>Questions get the query instruction BGE recommends for retrieval; chunks are embedded as is.
 */
@Component
@ConditionalOnProperty(name = "app.embedding.provider", havingValue = "local")
public class LocalEmbeddingClient implements EmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(LocalEmbeddingClient.class);

    /** BGE's instruction for short queries matched against passages. */
    static final String QUERY_INSTRUCTION = "Represent this sentence for searching relevant passages: ";

    private final EmbeddingModel model;

    public LocalEmbeddingClient() {
        this(new BgeSmallEnV15QuantizedEmbeddingModel());
    }

    LocalEmbeddingClient(EmbeddingModel model) {
        this.model = model;
        log.info("Embeddings: local model BGE small en v1.5 ({} dimensions, padded to {})",
            model.dimension(), Chunk.EMBEDDING_DIMENSIONS);
    }

    /**
     * BGE finds unrelated text more similar than Titan does, hence a higher threshold than the
     * 0.20 used with Titan. On the test data, answerable questions score 0.43 or more and
     * questions the documents don't cover up to about 0.41. The threshold sits below that
     * overlap on purpose: a vaguely worded question still reaches the model, and the few
     * uncovered questions above 0.35 are answered "not in the knowledge base" by the model.
     */
    @Override
    public double defaultMinScore() {
        return 0.35;
    }

    @Override
    public Embedding embed(String text) {
        return invoke(text);
    }

    @Override
    public Embedding embedQuery(String text) {
        return invoke(QUERY_INSTRUCTION + text);
    }

    private Embedding invoke(String text) {
        float[] raw;
        try {
            raw = model.embed(text).content().vector();
        } catch (RuntimeException e) {
            throw new EmbeddingException("Local embedding failed: " + e.getMessage(), e);
        }
        if (raw.length > Chunk.EMBEDDING_DIMENSIONS) {
            throw new EmbeddingException("Local model returned " + raw.length + " dimensions; at most "
                + Chunk.EMBEDDING_DIMENSIONS + " fit the embedding column");
        }
        float[] padded = new float[Chunk.EMBEDDING_DIMENSIONS];
        System.arraycopy(raw, 0, padded, 0, raw.length);
        return new Embedding(padded, 0);
    }
}
