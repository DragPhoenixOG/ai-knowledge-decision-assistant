package com.assistant.llm;

import com.assistant.config.AppProperties;
import com.assistant.config.LlmProviderProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Any model on Amazon Bedrock's OpenAI-compatible Chat Completions endpoint
 * ({@code LLM_PROVIDER=bedrock-openai}), e.g. DeepSeek, Kimi or Mistral through
 * {@code https://bedrock-mantle.<region>.api.aws/v1}. Authenticates with a Bedrock API key
 * ({@code AWS_BEARER_TOKEN_BEDROCK}) as a bearer token; the model is {@code BEDROCK_LLM_MODEL_ID}.
 *
 * <p>The prompts, parsing and refusal handling are the same as for Claude (see
 * {@link AbstractLlmClient}); only the wire format differs. Request: {@code model},
 * {@code max_tokens}, a system and a user message, and for the decomposition call a
 * {@code response_format} JSON schema when structured outputs are on. If the model rejects
 * {@code response_format} (an HTTP 400 that names it), the call is repeated once without it
 * and the reply is parsed defensively, as for any free-text JSON; that model is then sent no
 * schema again until a restart, so later questions don't pay for the rejected request.
 * Response: {@code choices[0].message.content};
 * a {@code <think>...</think>} block some reasoning models put first is removed.
 * {@code finish_reason} {@code length} counts as truncated and {@code content_filter} as a refusal.
 *
 * <p>The answer can also be streamed ({@link #invokeStreaming}): the request asks for
 * {@code "stream": true} and each piece of text is handed on as it arrives (see
 * {@link ChatCompletionStream}).
 *
 * <p>Same failure policy as the AWS SDK client: throttling (429), 5xx and timeouts are retried
 * once after a short backoff with jitter, within {@code BEDROCK_CALL_TIMEOUT}; every other
 * error fails at once and becomes {@code LLM_UNAVAILABLE} for the visitor.
 */
@Component
@ConditionalOnProperty(name = "app.llm.provider", havingValue = LlmProviderProperties.BEDROCK_OPENAI)
public class OpenAiCompatibleLlmClient extends AbstractLlmClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleLlmClient.class);
    private static final Pattern THINK_BLOCK = Pattern.compile("(?s)^\\s*<think>.*?</think>\\s*");
    private static final int MAX_ERROR_BODY = 300;

    private final HttpClient http;
    private final URI endpoint;
    private final String apiKey;
    private final long backoffMillis;
    /** Models that answered a schema with a 400: they get free-text JSON prompts from then on. */
    private final Set<String> modelsWithoutSchema = ConcurrentHashMap.newKeySet();

    @Autowired
    public OpenAiCompatibleLlmClient(ObjectMapper objectMapper, PromptTemplates prompts, DecompositionParser parser,
                                     AppProperties props, LlmProviderProperties provider) {
        this(objectMapper, prompts, parser, props, provider, 500);
    }

    OpenAiCompatibleLlmClient(ObjectMapper objectMapper, PromptTemplates prompts, DecompositionParser parser,
                              AppProperties props, LlmProviderProperties provider, long backoffMillis) {
        super(objectMapper, prompts, parser, props);
        String baseUrl = StringUtils.hasText(provider.baseUrl()) ? provider.baseUrl().strip() : "";
        this.endpoint = baseUrl.isEmpty() ? null : URI.create(baseUrl.replaceAll("/+$", "") + "/chat/completions");
        this.apiKey = provider.apiKey() == null ? "" : provider.apiKey().strip();
        this.backoffMillis = backoffMillis;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        if (endpoint == null) {
            log.warn("LLM_BASE_URL is not set: questions will fail with LLM_UNAVAILABLE until it is.");
        }
        if (apiKey.isEmpty()) {
            log.warn("AWS_BEARER_TOKEN_BEDROCK is not set: questions will fail with LLM_UNAVAILABLE until it is.");
        }
        if (!StringUtils.hasText(settings.llmModelId())) {
            log.warn("BEDROCK_LLM_MODEL_ID is not set: questions will fail with LLM_UNAVAILABLE until it is.");
        }
        log.info("LLM provider: OpenAI-compatible endpoint {} with model {}", endpoint, settings.llmModelId());
    }

    @Override
    protected Reply invoke(String purpose, String system, String user, Map<String, Object> schema) {
        String modelId = settings.llmModelId();
        if (!StringUtils.hasText(modelId)) {
            throw new LlmException("BEDROCK_LLM_MODEL_ID is not set");
        }
        if (endpoint == null || apiKey.isEmpty()) {
            throw new LlmException("LLM_BASE_URL and AWS_BEARER_TOKEN_BEDROCK must be set for LLM_PROVIDER=bedrock-openai");
        }
        log.debug("LLM {} prompt, user message:\n{}", purpose, user);
        long started = System.nanoTime();

        Map<String, Object> sentSchema = modelsWithoutSchema.contains(modelId) ? null : schema;
        HttpResponse<String> response = send(purpose, body(modelId, system, user, sentSchema, false));
        if (sentSchema != null && rejectsSchema(response)) {
            modelsWithoutSchema.add(modelId);
            log.warn("LLM {}: model {} rejected response_format (HTTP 400); retrying without a schema, and sending "
                + "it none from now on", purpose, modelId);
            response = send(purpose, body(modelId, system, user, null, false));
        }
        if (response.statusCode() / 100 != 2) {
            throw new LlmException("OpenAI-compatible " + purpose + " call to " + modelId + " failed: HTTP "
                + response.statusCode() + " " + abbreviate(response.body()));
        }

        try {
            JsonNode json = objectMapper.readTree(response.body());
            JsonNode choice = json.path("choices").path(0);
            String text = THINK_BLOCK.matcher(choice.path("message").path("content").asText("")).replaceFirst("");
            Reply reply = new Reply(text, stopReason(choice.path("finish_reason").asText("")));
            JsonNode usage = json.path("usage");
            // Reasoning models count their hidden thinking as output tokens; it is most of the wait.
            int reasoningTokens = usage.path("completion_tokens_details").path("reasoning_tokens").asInt();
            log.info("LLM {} call: model={} stop_reason={} input_tokens={} output_tokens={}{} in {} ms", purpose,
                modelId, reply.stopReason(), usage.path("prompt_tokens").asInt(),
                usage.path("completion_tokens").asInt(),
                reasoningTokens > 0 ? " (reasoning_tokens=" + reasoningTokens + ")" : "",
                (System.nanoTime() - started) / 1_000_000);
            log.debug("LLM {} reply:\n{}", purpose, reply.text());
            return reply;
        } catch (IOException e) {
            throw new LlmException("Could not read the OpenAI-compatible " + purpose + " response", e);
        }
    }

    /**
     * One streamed call. Throttling, 5xx and connection failures are retried once, as for
     * {@link #invoke}, but only before any text has been handed on: after that a repeat would show
     * the visitor the answer twice. The whole call, streaming included, ends within the call time limit.
     */
    @Override
    protected Reply invokeStreaming(String purpose, String system, String user, Consumer<String> onText) {
        String modelId = settings.llmModelId();
        if (!StringUtils.hasText(modelId)) {
            throw new LlmException("BEDROCK_LLM_MODEL_ID is not set");
        }
        if (endpoint == null || apiKey.isEmpty()) {
            throw new LlmException("LLM_BASE_URL and AWS_BEARER_TOKEN_BEDROCK must be set for LLM_PROVIDER=bedrock-openai");
        }
        log.debug("LLM {} prompt (streamed), user message:\n{}", purpose, user);
        long started = System.nanoTime();
        long deadline = started + settings.callTimeout().toNanos();
        HttpRequest request = request(body(modelId, system, user, null, true), "text/event-stream");
        for (int attempt = 1; ; attempt++) {
            ChatCompletionStream stream = new ChatCompletionStream(objectMapper, onText);
            String failure;
            try {
                HttpResponse<String> response = sendStreaming(purpose, request, stream, deadline);
                int status = response.statusCode();
                if (status / 100 == 2) {
                    String text = THINK_BLOCK.matcher(stream.fullText()).replaceFirst("");
                    Reply reply = new Reply(text, stopReason(stream.finishReason()));
                    JsonNode usage = stream.usage();
                    log.info("LLM {} call (streamed): model={} stop_reason={} input_tokens={} output_tokens={} "
                            + "first text after {} ms, in {} ms", purpose, modelId, reply.stopReason(),
                        usage.path("prompt_tokens").asInt(), usage.path("completion_tokens").asInt(),
                        stream.millisToFirstText(), (System.nanoTime() - started) / 1_000_000);
                    log.debug("LLM {} reply:\n{}", purpose, reply.text());
                    return reply;
                }
                failure = "HTTP " + status + " " + abbreviate(response.body());
                if ((status != 429 && status / 100 != 5) || attempt >= 2) {
                    throw new LlmException("OpenAI-compatible " + purpose + " call to " + modelId + " failed: " + failure);
                }
            } catch (IOException e) {
                failure = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
                if (stream.emittedText() || attempt >= 2) {
                    throw new LlmException("OpenAI-compatible " + purpose + " call failed: " + failure, e);
                }
            }
            pauseBeforeRetry(purpose, attempt, failure, deadline);
        }
    }

    /**
     * Sends a streamed request and waits for the whole body, which {@code stream} reads as it
     * arrives. An error response is read as a string instead.
     */
    private HttpResponse<String> sendStreaming(String purpose, HttpRequest request, ChatCompletionStream stream,
                                               long deadline) throws IOException {
        CompletableFuture<HttpResponse<String>> response = http.sendAsync(request, info -> info.statusCode() / 100 == 2
            ? HttpResponse.BodySubscribers.fromLineSubscriber(stream, s -> "", StandardCharsets.UTF_8, null)
            : HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8));
        try {
            return response.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            response.cancel(true);
            throw new LlmException("OpenAI-compatible " + purpose + " call did not finish within "
                + settings.callTimeout().toSeconds() + " s");
        } catch (InterruptedException e) {
            // The pipeline cancelled this answer: stop the request too.
            response.cancel(true);
            Thread.currentThread().interrupt();
            throw new LlmException("OpenAI-compatible " + purpose + " call was cancelled", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            throw new LlmException("OpenAI-compatible " + purpose + " call failed", e.getCause());
        }
    }

    private HttpRequest request(String body, String accept) {
        return HttpRequest.newBuilder(endpoint)
            .timeout(settings.attemptTimeout())
            .header("Authorization", "Bearer " + apiKey)
            .header("Content-Type", "application/json")
            .header("Accept", accept)
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    }

    private String body(String modelId, String system, String user, Map<String, Object> schema, boolean stream) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", modelId);
        body.put("max_tokens", settings.llmMaxTokens());
        if (stream) {
            body.put("stream", true);
        }
        body.put("messages", List.of(
            Map.of("role", "system", "content", system),
            Map.of("role", "user", "content", user)));
        if (schema != null) {
            body.put("response_format", Map.of("type", "json_schema",
                "json_schema", Map.of("name", "question_decomposition", "strict", true, "schema", schema)));
        }
        try {
            return objectMapper.writeValueAsString(body);
        } catch (IOException e) {
            throw new IllegalStateException("Could not serialise the LLM request", e);
        }
    }

    /** One call with at most one retry for throttling, 5xx and timeouts, within the call time limit. */
    private HttpResponse<String> send(String purpose, String body) {
        long deadline = System.nanoTime() + settings.callTimeout().toNanos();
        HttpRequest request = request(body, "application/json");
        for (int attempt = 1; ; attempt++) {
            String failure;
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                if (status != 429 && status / 100 != 5) {
                    return response;
                }
                failure = "HTTP " + status + " " + abbreviate(response.body());
                if (attempt >= 2) {
                    return response;
                }
            } catch (IOException e) {
                failure = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
                if (attempt >= 2) {
                    throw new LlmException("OpenAI-compatible " + purpose + " call failed: " + failure, e);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new LlmException("OpenAI-compatible " + purpose + " call was interrupted", e);
            }
            pauseBeforeRetry(purpose, attempt, failure, deadline);
        }
    }

    /** Backoff with jitter before the one retry, if the call's time limit leaves room for another attempt. */
    private void pauseBeforeRetry(String purpose, int attempt, String failure, long deadline) {
        long wait = backoffMillis + ThreadLocalRandom.current().nextLong(backoffMillis + 1);
        if (System.nanoTime() + Duration.ofMillis(wait).plus(settings.attemptTimeout()).toNanos() > deadline) {
            throw new LlmException("OpenAI-compatible " + purpose + " call failed and no time is left to retry: "
                + failure);
        }
        log.warn("LLM {} attempt {} failed ({}); retrying in {} ms", purpose, attempt, failure, wait);
        try {
            Thread.sleep(wait);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("OpenAI-compatible " + purpose + " call was interrupted", e);
        }
    }

    /** OpenAI finish reasons in the vocabulary {@link Reply} understands. */
    private static String stopReason(String finishReason) {
        return switch (finishReason) {
            case "length" -> "max_tokens";
            case "content_filter" -> "refusal";
            default -> finishReason;
        };
    }

    /** A 400 whose error is about the schema, not e.g. an unknown model or an unsupported API. */
    private static boolean rejectsSchema(HttpResponse<String> response) {
        String body = response.body() == null ? "" : response.body().toLowerCase(java.util.Locale.ROOT);
        return response.statusCode() == 400
            && (body.contains("response_format") || body.contains("json_schema") || body.contains("structured"));
    }

    private static String abbreviate(String body) {
        String s = body == null ? "" : body.replaceAll("\\s+", " ").strip();
        return s.length() > MAX_ERROR_BODY ? s.substring(0, MAX_ERROR_BODY) + "..." : s;
    }
}
