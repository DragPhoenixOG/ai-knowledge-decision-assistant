package com.assistant.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/** Application settings bound from the {@code app.*} keys in application.yml. */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
    String baseUrl,
    Jwt jwt,
    Aws aws,
    Bedrock bedrock,
    Storage storage,
    KnowledgeBase knowledgeBase,
    Chunking chunking) {

    public record Jwt(String secret, Duration ttl, String issuer) {
    }

    public record Aws(String region, String accessKeyId, String secretAccessKey, String sessionToken) {
    }

    public record Bedrock(String embeddingModelId, String llmModelId) {
    }

    public record Storage(String root) {
    }

    public record KnowledgeBase(
        int maxDocuments,
        int maxPages,
        DataSize maxFileSize,
        int embeddingConcurrency,
        Duration staleProcessingAfter) {
    }

    public record Chunking(int targetTokens, int minTokens, int maxTokens, double overlapRatio) {
    }

    /** Frontend origin without a trailing slash. */
    public String normalizedBaseUrl() {
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }
}
