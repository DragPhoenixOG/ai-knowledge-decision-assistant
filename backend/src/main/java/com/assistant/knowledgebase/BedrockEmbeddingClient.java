package com.assistant.knowledgebase;

import com.assistant.config.AppProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelRequest;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelResponse;

/**
 * Embeddings from Bedrock via InvokeModel ({@code EMBEDDING_PROVIDER=bedrock}, the default). Two model families are supported, chosen by
 * {@code BEDROCK_EMBEDDING_MODEL_ID}; both give {@value Chunk#EMBEDDING_DIMENSIONS} dimensions,
 * matching the {@code vector(1024)} column:
 *
 * <ul>
 *   <li><b>Amazon Titan Text Embeddings v2</b> ({@code amazon.titan-embed-text-v2:0}, the
 *       default): 1024 dimensions requested explicitly, normalised to unit length.</li>
 *   <li><b>Cohere Embed v3</b> ({@code cohere.embed-english-v3}, {@code cohere.embed-multilingual-v3}):
 *       always 1024 dimensions. Chunks are sent as {@code search_document} and questions as
 *       {@code search_query}, as Cohere recommends for retrieval. Text past Cohere's input
 *       limit is truncated at the end rather than rejected.</li>
 * </ul>
 *
 * <p>Vectors from different models are not comparable, so after changing the model, every
 * document must be re-uploaded.
 */
@Component
@ConditionalOnProperty(name = "app.embedding.provider", havingValue = "bedrock", matchIfMissing = true)
public class BedrockEmbeddingClient implements EmbeddingClient {

    private final BedrockRuntimeClient bedrock;
    private final ObjectMapper objectMapper;
    private final String modelId;
    private final boolean cohere;

    public BedrockEmbeddingClient(BedrockRuntimeClient bedrock, ObjectMapper objectMapper, AppProperties props) {
        this.bedrock = bedrock;
        this.objectMapper = objectMapper;
        this.modelId = props.bedrock().embeddingModelId();
        this.cohere = modelId.contains("cohere.embed");
    }

    @Override
    public Embedding embed(String text) {
        return invoke(text, "search_document");
    }

    @Override
    public Embedding embedQuery(String text) {
        return invoke(text, "search_query");
    }

    private Embedding invoke(String text, String cohereInputType) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            if (cohere) {
                body.put("texts", List.of(text));
                body.put("input_type", cohereInputType);
                body.put("truncate", "END");
            } else {
                body.put("inputText", text);
                body.put("dimensions", Chunk.EMBEDDING_DIMENSIONS);
                body.put("normalize", true);
            }

            InvokeModelResponse response = bedrock.invokeModel(InvokeModelRequest.builder()
                .modelId(modelId)
                .contentType("application/json")
                .accept("application/json")
                .body(SdkBytes.fromUtf8String(objectMapper.writeValueAsString(body)))
                .build());

            JsonNode json = objectMapper.readTree(response.body().asInputStream());
            JsonNode values = cohere ? json.path("embeddings").path(0) : json.path("embedding");
            if (!values.isArray() || values.size() != Chunk.EMBEDDING_DIMENSIONS) {
                throw new EmbeddingException("Model " + modelId + " returned " + values.size()
                    + " dimensions; expected " + Chunk.EMBEDDING_DIMENSIONS
                    + ". BEDROCK_EMBEDDING_MODEL_ID must be Titan Text Embeddings v2 or Cohere Embed v3.");
            }
            float[] vector = new float[values.size()];
            for (int i = 0; i < vector.length; i++) {
                vector[i] = (float) values.get(i).asDouble();
            }
            // Titan reports its token count; Cohere doesn't, and 0 makes the caller estimate it.
            return new Embedding(vector, json.path("inputTextTokenCount").asInt(0));
        } catch (SdkException e) {
            throw new EmbeddingException("Bedrock embedding call to " + modelId + " failed: " + e.getMessage(), e);
        } catch (IOException e) {
            throw new EmbeddingException("Could not read the Bedrock embedding response", e);
        }
    }
}
