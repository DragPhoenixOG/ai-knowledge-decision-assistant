package com.assistant.llm;

import com.assistant.config.AppProperties;
import com.assistant.decision.DecisionCatalog;
import com.assistant.decision.DecisionResult;
import com.assistant.knowledgebase.RetrievedChunk;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelRequest;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelResponse;

/**
 * Claude on Amazon Bedrock through the AWS SDK's InvokeModel, with a Messages API request body.
 *
 * <p>Request: {@code anthropic_version}, {@code max_tokens}, {@code system} and one user
 * message (the model comes from the request's model ID, not the body). The decomposition call
 * also sends {@code output_config.format} with a JSON schema, unless structured outputs are
 * turned off. Response: only {@code text} content blocks are read; newer models may put
 * {@code thinking} blocks first, which are skipped. {@code stop_reason} is checked before the
 * text is used.
 */
@Component
public class BedrockLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(BedrockLlmClient.class);

    static final String ANTHROPIC_VERSION = "bedrock-2023-05-31";

    private final BedrockRuntimeClient bedrock;
    private final ObjectMapper objectMapper;
    private final PromptTemplates prompts;
    private final DecompositionParser parser;
    private final AppProperties.Bedrock settings;

    public BedrockLlmClient(BedrockRuntimeClient bedrock, ObjectMapper objectMapper, PromptTemplates prompts,
                            DecompositionParser parser, AppProperties props) {
        this.bedrock = bedrock;
        this.objectMapper = objectMapper;
        this.prompts = prompts;
        this.parser = parser;
        this.settings = props.bedrock();
        if (!StringUtils.hasText(settings.llmModelId())) {
            log.warn("BEDROCK_LLM_MODEL_ID is not set: questions will fail with LLM_UNAVAILABLE until it is.");
        }
    }

    @Override
    public Decomposition understand(String question, List<RetrievedChunk> context) {
        String system = prompts.render(PromptTemplates.DECOMPOSITION_SYSTEM,
            Map.of("decision_catalog", DecisionCatalog.promptText()));
        String user = prompts.render(PromptTemplates.DECOMPOSITION_USER,
            Map.of("documents", formatDocuments(context), "question", question));

        Reply reply = invoke("decomposition", system, user,
            settings.llmStructuredOutput() ? DecompositionSchema.SCHEMA : null);
        if (reply.isRefusal()) {
            log.warn("Decomposition declined by the model (stop_reason=refusal)");
            return Decomposition.fallback("The model declined to analyse the question");
        }
        if (reply.isTruncated()) {
            log.warn("Decomposition hit max_tokens; using the fallback");
            return Decomposition.fallback("The model's reply was cut off");
        }
        return parser.parse(reply.text());
    }

    @Override
    public String generateAnswer(String question, Decomposition decomposition, List<DecisionResult> decisions,
                                 List<RetrievedChunk> context) {
        String user = prompts.render(PromptTemplates.ANSWER_USER, Map.of(
            "documents", formatDocuments(context),
            "decisions", formatDecisions(decisions),
            "question_type", decomposition.questionType().json(),
            "question", question));

        Reply reply = invoke("answer", prompts.render(PromptTemplates.ANSWER_SYSTEM, Map.of()), user, null);
        if (reply.isRefusal()) {
            log.warn("Answer declined by the model (stop_reason=refusal)");
            return NOT_IN_KNOWLEDGE_BASE;
        }
        String text = reply.text().strip();
        if (text.isEmpty()) {
            throw new LlmException("The model returned an empty answer (stop_reason=" + reply.stopReason() + ")");
        }
        if (text.startsWith(NOT_IN_KNOWLEDGE_BASE)) {
            return NOT_IN_KNOWLEDGE_BASE;
        }
        if (reply.isTruncated()) {
            log.warn("Answer hit max_tokens ({}); returning it truncated", settings.llmMaxTokens());
            text = text + " …";
        }
        return text;
    }

    /** Retrieved chunks as labelled documents; the label is the exact citation format. */
    static String formatDocuments(List<RetrievedChunk> chunks) {
        if (chunks.isEmpty()) {
            return "(none)";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < chunks.size(); i++) {
            RetrievedChunk chunk = chunks.get(i);
            out.append("<document index=\"").append(i + 1).append("\" source=\"")
                .append(chunk.citation().replace("\"", "'")).append("\">\n")
                // A chunk can't close its own tag and pose as the next instruction block.
                .append(chunk.text().replace("</document", "</ document").strip())
                .append("\n</document>\n");
        }
        return out.toString().strip();
    }

    private String formatDecisions(List<DecisionResult> decisions) {
        if (decisions.isEmpty()) {
            return "(none: no structured decision was needed for this question)";
        }
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(decisions);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialise decision results", e);
        }
    }

    private Reply invoke(String purpose, String system, String user, Map<String, Object> schema) {
        String modelId = settings.llmModelId();
        if (!StringUtils.hasText(modelId)) {
            throw new LlmException("BEDROCK_LLM_MODEL_ID is not set");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("anthropic_version", ANTHROPIC_VERSION);
        body.put("max_tokens", settings.llmMaxTokens());
        body.put("system", system);
        body.put("messages", List.of(Map.of("role", "user", "content", user)));
        Map<String, Object> outputConfig = new LinkedHashMap<>();
        if (StringUtils.hasText(settings.llmEffort())) {
            outputConfig.put("effort", settings.llmEffort().strip());
        }
        if (schema != null) {
            outputConfig.put("format", Map.of("type", "json_schema", "schema", schema));
        }
        if (!outputConfig.isEmpty()) {
            body.put("output_config", outputConfig);
        }

        // Off by default (LOGGING_LEVEL_COM_ASSISTANT_LLM=DEBUG turns it on): shows how the
        // excerpts and decision results are combined into the prompt, e.g. for a demo.
        log.debug("LLM {} prompt, user message:\n{}", purpose, user);
        long started = System.nanoTime();
        try {
            InvokeModelResponse response = bedrock.invokeModel(InvokeModelRequest.builder()
                .modelId(modelId)
                .contentType("application/json")
                .accept("application/json")
                .body(SdkBytes.fromUtf8String(objectMapper.writeValueAsString(body)))
                .build());
            JsonNode json = objectMapper.readTree(response.body().asInputStream());

            StringBuilder text = new StringBuilder();
            for (JsonNode block : json.path("content")) {
                if ("text".equals(block.path("type").asText())) {
                    text.append(block.path("text").asText());
                }
            }
            Reply reply = new Reply(text.toString(), json.path("stop_reason").asText(""));
            log.info("LLM {} call: model={} stop_reason={} input_tokens={} output_tokens={} in {} ms", purpose,
                modelId, reply.stopReason(), json.path("usage").path("input_tokens").asInt(),
                json.path("usage").path("output_tokens").asInt(), (System.nanoTime() - started) / 1_000_000);
            // Only the text blocks: any thinking block was skipped above and is never logged.
            log.debug("LLM {} reply:\n{}", purpose, reply.text());
            return reply;
        } catch (SdkException e) {
            throw new LlmException("Bedrock " + purpose + " call to " + modelId + " failed: " + e.getMessage(), e);
        } catch (IOException e) {
            throw new LlmException("Could not read the Bedrock " + purpose + " response", e);
        }
    }

    record Reply(String text, String stopReason) {

        boolean isRefusal() {
            return "refusal".equals(stopReason);
        }

        boolean isTruncated() {
            return "max_tokens".equals(stopReason);
        }
    }
}
