package com.assistant.knowledgebase;

import com.assistant.config.AppProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelRequest;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelResponse;

/**
 * Embeddings from Amazon Titan Text Embeddings v2 via Bedrock InvokeModel.
 *
 * <p>Requests 1024 dimensions (Titan v2's default, matching the {@code vector(1024)}
 * column) with unit-length normalisation, which suits cosine similarity.
 */
@Component
public class BedrockEmbeddingClient implements EmbeddingClient {

    private final BedrockRuntimeClient bedrock;
    private final ObjectMapper objectMapper;
    private final String modelId;

    public BedrockEmbeddingClient(BedrockRuntimeClient bedrock, ObjectMapper objectMapper, AppProperties props) {
        this.bedrock = bedrock;
        this.objectMapper = objectMapper;
        this.modelId = props.bedrock().embeddingModelId();
    }

    @Override
    public Embedding embed(String text) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("inputText", text);
            body.put("dimensions", Chunk.EMBEDDING_DIMENSIONS);
            body.put("normalize", true);

            InvokeModelResponse response = bedrock.invokeModel(InvokeModelRequest.builder()
                .modelId(modelId)
                .contentType("application/json")
                .accept("application/json")
                .body(SdkBytes.fromUtf8String(objectMapper.writeValueAsString(body)))
                .build());

            JsonNode json = objectMapper.readTree(response.body().asInputStream());
            JsonNode values = json.path("embedding");
            if (!values.isArray() || values.size() != Chunk.EMBEDDING_DIMENSIONS) {
                throw new EmbeddingException("Model " + modelId + " returned " + values.size()
                    + " dimensions; expected " + Chunk.EMBEDDING_DIMENSIONS
                    + ". BEDROCK_EMBEDDING_MODEL_ID must be a Titan Text Embeddings v2 model.");
            }
            float[] vector = new float[values.size()];
            for (int i = 0; i < vector.length; i++) {
                vector[i] = (float) values.get(i).asDouble();
            }
            return new Embedding(vector, json.path("inputTextTokenCount").asInt(0));
        } catch (SdkException e) {
            throw new EmbeddingException("Bedrock embedding call to " + modelId + " failed: " + e.getMessage(), e);
        } catch (IOException e) {
            throw new EmbeddingException("Could not read the Bedrock embedding response", e);
        }
    }
}
