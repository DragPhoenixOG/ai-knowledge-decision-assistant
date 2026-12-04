package com.assistant.knowledgebase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.assistant.config.AppProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelRequest;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelResponse;

/** The request body and response parsing for each supported embedding model, against a mocked Bedrock client. */
class BedrockEmbeddingClientTest {

    private final ObjectMapper json = new ObjectMapper();
    private final BedrockRuntimeClient bedrock = mock(BedrockRuntimeClient.class);
    private final ArgumentCaptor<InvokeModelRequest> request = ArgumentCaptor.forClass(InvokeModelRequest.class);

    @Test
    void titanAsksFor1024NormalisedDimensionsAndReadsTheTokenCount() throws Exception {
        reply(Map.of("embedding", vector(1024), "inputTextTokenCount", 7));

        EmbeddingClient.Embedding e = client("amazon.titan-embed-text-v2:0").embed("Smoking is not allowed.");

        assertThat(e.vector()).hasSize(1024);
        assertThat(e.inputTokens()).isEqualTo(7);
        JsonNode body = sentBody();
        assertThat(body.path("inputText").asText()).isEqualTo("Smoking is not allowed.");
        assertThat(body.path("dimensions").asInt()).isEqualTo(1024);
        assertThat(body.path("normalize").asBoolean()).isTrue();
        assertThat(request.getValue().modelId()).isEqualTo("amazon.titan-embed-text-v2:0");
    }

    @Test
    void titanEmbedsQuestionsTheSameWayAsChunks() throws Exception {
        reply(Map.of("embedding", vector(1024)));

        client("amazon.titan-embed-text-v2:0").embedQuery("Can I smoke?");

        assertThat(sentBody().path("inputText").asText()).isEqualTo("Can I smoke?");
        assertThat(sentBody().has("input_type")).isFalse();
    }

    @Test
    void cohereSendsChunksAsSearchDocuments() throws Exception {
        reply(Map.of("embeddings", java.util.List.of(vector(1024)), "response_type", "embeddings_floats"));

        EmbeddingClient.Embedding e = client("cohere.embed-english-v3").embed("Smoking is not allowed.");

        assertThat(e.vector()).hasSize(1024).startsWith(0.5f);
        assertThat(e.inputTokens()).isZero();            // unknown, so ingestion estimates it
        JsonNode body = sentBody();
        assertThat(body.path("texts").get(0).asText()).isEqualTo("Smoking is not allowed.");
        assertThat(body.path("input_type").asText()).isEqualTo("search_document");
        assertThat(body.path("truncate").asText()).isEqualTo("END");
        assertThat(body.has("inputText")).isFalse();
    }

    @Test
    void cohereSendsQuestionsAsSearchQueries() throws Exception {
        reply(Map.of("embeddings", java.util.List.of(vector(1024))));

        client("cohere.embed-multilingual-v3").embedQuery("Can I smoke in my room?");

        assertThat(sentBody().path("input_type").asText()).isEqualTo("search_query");
    }

    @Test
    void aVectorOfTheWrongSizeIsRejected() {
        reply(Map.of("embeddings", java.util.List.of(vector(384))));

        assertThatThrownBy(() -> client("cohere.embed-english-v3").embed("text"))
            .isInstanceOf(EmbeddingException.class)
            .hasMessageContaining("returned 384 dimensions; expected 1024");
    }

    private EmbeddingClient client(String modelId) {
        AppProperties props = new AppProperties(null, null, null, null,
            new AppProperties.Bedrock(modelId, "llm", 8192, "", true, Duration.ofSeconds(60), Duration.ofSeconds(130)),
            null, null, null, null, null);
        return new BedrockEmbeddingClient(bedrock, json, props);
    }

    private void reply(Map<String, ?> response) {
        try {
            when(bedrock.invokeModel(request.capture())).thenReturn(InvokeModelResponse.builder()
                .body(SdkBytes.fromUtf8String(json.writeValueAsString(response))).build());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode sentBody() throws Exception {
        return json.readTree(request.getValue().body().asUtf8String());
    }

    private static java.util.List<Double> vector(int size) {
        return Collections.nCopies(size, 0.5);
    }
}
