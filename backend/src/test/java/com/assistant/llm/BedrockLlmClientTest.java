package com.assistant.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.assistant.config.AppProperties;
import com.assistant.decision.DecisionResult;
import com.assistant.decision.DecisionType;
import com.assistant.knowledgebase.RetrievedChunk;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelRequest;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelResponse;
import software.amazon.awssdk.services.bedrockruntime.model.ThrottlingException;

/**
 * The Bedrock request and response handling, against a mocked Bedrock Runtime client:
 * the exact InvokeModel body, reading only text blocks, and stop_reason / failure handling.
 */
class BedrockLlmClientTest {

    private static final String MODEL = "global.anthropic.claude-haiku-5-5";
    private static final List<RetrievedChunk> CHUNKS = List.of(new RetrievedChunk(UUID.randomUUID(), UUID.randomUUID(),
        "Scholarship_Rules.pdf", 1, "Students in year 2 or above with a GPA of at least 7.5 are eligible.", 0.6, 0.4, 0.54));

    private final ObjectMapper json = new ObjectMapper();
    private final BedrockRuntimeClient bedrock = mock(BedrockRuntimeClient.class);
    private final ArgumentCaptor<InvokeModelRequest> request = ArgumentCaptor.forClass(InvokeModelRequest.class);

    @Test
    void decompositionSendsAMessagesBodyWithTheSchemaAndReadsOnlyTextBlocks() throws Exception {
        reply("""
            {"content": [
               {"type": "thinking", "thinking": ""},
               {"type": "text", "text": "{\\"question_type\\": \\"multi_condition_decision\\", \\"intent\\": \\"x\\", \\"facts\\": {\\"year\\": 3, \\"gpa\\": 8.2}, \\"decisions\\": [\\"merit_eligibility\\"]}"}],
             "stop_reason": "end_turn", "usage": {"input_tokens": 900, "output_tokens": 60}}""");

        Decomposition d = client(true).understand("I'm in 3rd year with a GPA of 8.2. Am I eligible?", CHUNKS);

        assertThat(d.fallback()).isFalse();
        assertThat(d.facts()).containsEntry("year", 3L).containsEntry("gpa", 8.2);
        assertThat(d.decisions()).containsExactly("merit_eligibility");

        assertThat(request.getValue().modelId()).isEqualTo(MODEL);
        JsonNode body = json.readTree(request.getValue().body().asUtf8String());
        assertThat(body.path("anthropic_version").asText()).isEqualTo("bedrock-2023-05-31");
        assertThat(body.path("max_tokens").asInt()).isEqualTo(8192);
        assertThat(body.has("model")).isFalse();                  // the model is the request's modelId
        assertThat(body.path("system").asText()).contains("merit_eligibility", "scholarship_strength");
        assertThat(body.path("messages").get(0).path("role").asText()).isEqualTo("user");
        assertThat(body.path("messages").get(0).path("content").asText())
            .contains("<question>\nI'm in 3rd year with a GPA of 8.2. Am I eligible?\n</question>")
            .contains("source=\"Scholarship_Rules.pdf — Page 1\"");
        JsonNode format = body.path("output_config").path("format");
        assertThat(format.path("type").asText()).isEqualTo("json_schema");
        assertThat(format.path("schema").path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(body.path("output_config").has("effort")).isFalse();
    }

    @Test
    void answerHandlesTheNotFoundMarkerRefusalsAndOutages() throws Exception {
        LlmClient llm = client(false);
        Decomposition decomposition = Decomposition.fallback("test");
        List<DecisionResult> decisions = List.of(new DecisionResult("merit_eligibility", DecisionType.BOOLEAN,
            DecisionResult.Status.DECIDED, false, "Holds a sports scholarship", Map.of(), List.of(),
            "merit_eligibility.not_eligible"));

        reply(text("  You are not eligible (Scholarship_Rules.pdf — Page 1).  ", "end_turn"));
        assertThat(llm.generateAnswer("Am I eligible?", decomposition, decisions, CHUNKS))
            .isEqualTo("You are not eligible (Scholarship_Rules.pdf — Page 1).");
        JsonNode body = json.readTree(request.getValue().body().asUtf8String());
        assertThat(body.has("output_config")).isFalse();          // plain-text answer, no schema
        assertThat(body.path("messages").get(0).path("content").asText())
            .contains("<decision_results>").contains("\"name\" : \"merit_eligibility\"")
            .contains("<question type=\"direct_info\">");

        reply(text("NOT_IN_KNOWLEDGE_BASE", "end_turn"));
        assertThat(llm.generateAnswer("Parking?", decomposition, List.of(), CHUNKS))
            .isEqualTo(LlmClient.NOT_IN_KNOWLEDGE_BASE);

        reply(text("", "refusal"));
        assertThat(llm.generateAnswer("Something unsafe", decomposition, List.of(), CHUNKS))
            .isEqualTo(LlmClient.NOT_IN_KNOWLEDGE_BASE);

        when(bedrock.invokeModel(any(InvokeModelRequest.class)))
            .thenThrow(ThrottlingException.builder().message("Too many requests").build());
        assertThatThrownBy(() -> llm.generateAnswer("Am I eligible?", decomposition, List.of(), CHUNKS))
            .isInstanceOf(LlmException.class);
    }

    @Test
    void truncatedDecompositionFallsBackAndAMissingModelIdFailsClearly() {
        reply(text("{\"question_type\": \"pol", "max_tokens"));
        assertThat(client(true).understand("What is the policy?", CHUNKS).fallback()).isTrue();

        LlmClient unconfigured = new BedrockLlmClient(bedrock, json, new PromptTemplates(),
            new DecompositionParser(json), props(""));
        assertThatThrownBy(() -> unconfigured.understand("Hello?", CHUNKS))
            .isInstanceOf(LlmException.class).hasMessageContaining("BEDROCK_LLM_MODEL_ID");
    }

    @Test
    void debugLogShowsTheCombinedPromptAndTheReplyButNeverAThinkingBlock() {
        Logger logger = (Logger) LoggerFactory.getLogger(BedrockLlmClient.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        Level previous = logger.getLevel();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
        try {
            reply("""
                {"content": [
                   {"type": "thinking", "thinking": "PRIVATE REASONING THAT MUST NOT BE LOGGED"},
                   {"type": "text", "text": "You are not eligible (Scholarship_Rules.pdf — Page 1)."}],
                 "stop_reason": "end_turn"}""");
            List<DecisionResult> decisions = List.of(new DecisionResult("merit_eligibility", DecisionType.BOOLEAN,
                DecisionResult.Status.DECIDED, false, "Holds a sports scholarship", Map.of(), List.of(),
                "merit_eligibility.not_eligible"));
            client(false).generateAnswer("Am I eligible?", Decomposition.fallback("test"), decisions, CHUNKS);
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(previous);
        }

        List<String> debug = appender.list.stream().filter(e -> e.getLevel() == Level.DEBUG)
            .map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(debug).anySatisfy(m -> assertThat(m).startsWith("LLM answer prompt")
            .contains("<documents>", "source=\"Scholarship_Rules.pdf — Page 1\"")
            .contains("<decision_results>", "\"value\" : false", "merit_eligibility.not_eligible"));
        assertThat(debug).anySatisfy(m -> assertThat(m).startsWith("LLM answer reply")
            .contains("You are not eligible"));
        assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage)
            .noneMatch(m -> m.contains("PRIVATE REASONING"));
    }

    // ---------------------------------------------------------------- helpers

    private LlmClient client(boolean structuredOutput) {
        AppProperties props = new AppProperties(null, null, null, null,
            new AppProperties.Bedrock("titan", MODEL, 8192, "", structuredOutput, Duration.ofSeconds(60), Duration.ofSeconds(130)), null, null, null, null, null);
        return new BedrockLlmClient(bedrock, json, new PromptTemplates(), new DecompositionParser(json), props);
    }

    private static AppProperties props(String modelId) {
        return new AppProperties(null, null, null, null,
            new AppProperties.Bedrock("titan", modelId, 8192, "", true, Duration.ofSeconds(60), Duration.ofSeconds(130)), null, null, null, null, null);
    }

    private void reply(String responseBody) {
        when(bedrock.invokeModel(request.capture())).thenReturn(
            InvokeModelResponse.builder().body(SdkBytes.fromUtf8String(responseBody)).build());
    }

    private String text(String text, String stopReason) {
        try {
            return json.writeValueAsString(Map.of(
                "content", List.of(Map.of("type", "text", "text", text)), "stop_reason", stopReason));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
