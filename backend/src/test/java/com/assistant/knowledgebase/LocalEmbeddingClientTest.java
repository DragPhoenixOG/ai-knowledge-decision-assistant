package com.assistant.knowledgebase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The local embedding client: padding, the query instruction, and the real model's output. */
class LocalEmbeddingClientTest {

    @Test
    void vectorsArePaddedWithZerosToTheColumnSize() {
        LocalEmbeddingClient client = new LocalEmbeddingClient(new StubModel(new float[] {0.6f, 0.8f}));

        float[] vector = client.embed("Breakfast is served from 07:00.").vector();

        assertThat(vector).hasSize(Chunk.EMBEDDING_DIMENSIONS);
        assertThat(vector[0]).isEqualTo(0.6f);
        assertThat(vector[1]).isEqualTo(0.8f);
        for (int i = 2; i < vector.length; i++) {
            assertThat(vector[i]).isZero();
        }
    }

    @Test
    void questionsGetTheQueryInstructionAndChunksDont() {
        StubModel model = new StubModel(new float[] {1f});
        LocalEmbeddingClient client = new LocalEmbeddingClient(model);

        client.embed("Pets cost INR 1,500 per night.");
        client.embedQuery("Do you allow pets?");

        assertThat(model.texts).containsExactly("Pets cost INR 1,500 per night.",
            LocalEmbeddingClient.QUERY_INSTRUCTION + "Do you allow pets?");
    }

    @Test
    void modelFailuresAndOversizedVectorsBecomeEmbeddingExceptions() {
        EmbeddingModel failing = new StubModel(null);
        assertThatThrownBy(() -> new LocalEmbeddingClient(failing).embed("x")).isInstanceOf(EmbeddingException.class);

        EmbeddingModel tooLarge = new StubModel(new float[Chunk.EMBEDDING_DIMENSIONS + 1]);
        assertThatThrownBy(() -> new LocalEmbeddingClient(tooLarge).embed("x"))
            .isInstanceOf(EmbeddingException.class)
            .hasMessageContaining("dimensions");
    }

    @Test
    void itHasItsOwnNotFoundThreshold() {
        assertThat(new LocalEmbeddingClient(new StubModel(new float[] {1f})).defaultMinScore()).isEqualTo(0.40);
    }

    @Test
    void theRealModelRanksTheMatchingPassageHigher() {
        LocalEmbeddingClient client = new LocalEmbeddingClient();
        float[] question = client.embedQuery("What time is breakfast on Sunday?").vector();
        float[] match = client.embed("Breakfast is served in the restaurant from 07:00 to 11:00 on weekends.").vector();
        float[] other = client.embed("Smoking in a room incurs a cleaning fee of INR 7,500.").vector();

        assertThat(dot(match, match)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(0.01));
        assertThat(dot(question, match)).isGreaterThan(dot(question, other));
    }

    private static double dot(float[] a, float[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += a[i] * b[i];
        }
        return sum;
    }

    /** Returns a fixed vector, or throws if it has none; records the texts it was given. */
    private static final class StubModel implements EmbeddingModel {

        private final float[] vector;
        final List<String> texts = new ArrayList<>();

        StubModel(float[] vector) {
            this.vector = vector;
        }

        @Override
        public Response<List<Embedding>> embedAll(List<TextSegment> segments) {
            if (vector == null) {
                throw new IllegalStateException("ONNX runtime failed");
            }
            List<Embedding> out = new ArrayList<>();
            for (TextSegment segment : segments) {
                texts.add(segment.text());
                out.add(Embedding.from(vector.clone()));
            }
            return Response.from(out);
        }

        @Override
        public int dimension() {
            return vector == null ? 384 : vector.length;
        }
    }
}
