package com.assistant.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/** Application settings bound from the {@code app.*} keys in application.yml. */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
    String baseUrl,
    String apiBaseUrl,
    Jwt jwt,
    Aws aws,
    Bedrock bedrock,
    Storage storage,
    KnowledgeBase knowledgeBase,
    Ask ask,
    Retrieval retrieval,
    Chunking chunking) {

    public record Jwt(String secret, Duration ttl, String issuer) {
    }

    public record Aws(String region, String accessKeyId, String secretAccessKey, String sessionToken) {
    }

    public record Bedrock(
        String embeddingModelId,
        String llmModelId,
        int llmMaxTokens,
        String llmEffort,
        boolean llmStructuredOutput,
        /** Time limit for one HTTP attempt to Bedrock. */
        Duration attemptTimeout,
        /** Time limit for a whole call, including the retry and its backoff. */
        Duration callTimeout) {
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

    /**
     * @param maxHistoryTurns        earlier turns of the chat used for a follow-up question; older
     *                               ones the client sends are ignored
     * @param maxHistoryAnswerLength earlier answers are cut to this many characters
     * @param parallelAnswer         start the answer call together with the decomposition call
     *                               (see {@code AskPipelineService}); off, they run one after the other
     */
    public record Ask(int maxQuestionLength, int maxHistoryTurns, int maxHistoryAnswerLength,
                      boolean parallelAnswer) {
    }

    /** @param minScore the "not in the knowledge base" threshold; null means the embedding model's default */
    public record Retrieval(int topK, double vectorWeight, double keywordWeight, Double minScore) {
    }

    public record Chunking(int targetTokens, int minTokens, int maxTokens, double overlapRatio) {
    }

    /** Frontend origin without a trailing slash. */
    public String normalizedBaseUrl() {
        return stripTrailingSlash(baseUrl);
    }

    /** Backend public URL without a trailing slash. */
    public String normalizedApiBaseUrl() {
        return stripTrailingSlash(apiBaseUrl);
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
