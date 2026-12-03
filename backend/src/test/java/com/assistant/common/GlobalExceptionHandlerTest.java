package com.assistant.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.assistant.config.AppProperties;
import com.assistant.knowledgebase.EmbeddingException;
import com.assistant.llm.LlmException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.SQLException;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.unit.DataSize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/**
 * Phase 10: upstream and unexpected failures. Each exception carries the kind of detail a real
 * one would (AWS account IDs and ARNs, request IDs, the Neon host, SQL); the client must get
 * only {"error","message"} with a generic message, while the detail stays in the server log.
 */
class GlobalExceptionHandlerTest {

    private static final String[] INTERNALS = {
        "arn:", "123456789012", "Request ID", "Bedrock", "Titan", "anthropic", "neon.tech", "HikariPool",
        "password_hash", "SQL", "Exception", "at com.assistant"};

    private final ObjectMapper json = new ObjectMapper();
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new FailingController())
        .setControllerAdvice(new GlobalExceptionHandler(properties()))
        .build();

    static Stream<Arguments> failures() {
        return Stream.of(
            Arguments.of("llm", 503, "LLM_UNAVAILABLE",
                "The assistant is temporarily unavailable. Please try again in a moment."),
            Arguments.of("embedding", 503, "AI_SERVICE_UNAVAILABLE",
                "The AI service is temporarily unavailable. Please try again shortly."),
            Arguments.of("database-connect", 503, "SERVICE_UNAVAILABLE",
                "The service is temporarily unavailable. Please try again in a moment."),
            Arguments.of("database-pool", 503, "SERVICE_UNAVAILABLE",
                "The service is temporarily unavailable. Please try again in a moment."),
            Arguments.of("bug", 500, "INTERNAL_ERROR",
                "Something went wrong on our side. Please try again."),
            Arguments.of("too-large", 413, "FILE_TOO_LARGE",
                "File exceeds the maximum upload size of 10 MB."));
    }

    @ParameterizedTest(name = "{0} -> {1} {2}")
    @MethodSource("failures")
    void failureBecomesAGenericJsonErrorWithNoInternals(String failure, int status, String code, String message)
            throws Exception {
        MockHttpServletResponse response = mvc.perform(get("/fail/" + failure)).andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        String body = response.getContentAsString();
        JsonNode node = json.readTree(body);
        assertThat(node.properties()).extracting(Map.Entry::getKey).containsExactly("error", "message");
        assertThat(node.path("error").asText()).isEqualTo(code);
        assertThat(node.path("message").asText()).isEqualTo(message);
        assertThat(body).doesNotContain(INTERNALS);
    }

    @RestController
    static class FailingController {

        @GetMapping("/fail/{failure}")
        void fail(@PathVariable String failure) {
            throw switch (failure) {
                case "llm" -> new LlmException("Bedrock answer call to anthropic.claude-test failed: User: "
                    + "arn:aws:iam::123456789012:user/dev is not authorized to perform: bedrock:InvokeModel "
                    + "(Service: BedrockRuntime, Status Code: 403, Request ID: 0f1e2d3c)");
                case "embedding" -> new EmbeddingException("Titan embedding call failed: Rate exceeded "
                    + "(Service: BedrockRuntime, Status Code: 429, Request ID: 4b5a6978)");
                case "database-connect" -> new CannotCreateTransactionException(
                    "Could not open JPA EntityManager for transaction",
                    new SQLException("Connection to ep-quiet-sky-123456.eu-central-1.aws.neon.tech:5432 refused"));
                case "database-pool" -> new DataAccessResourceFailureException(
                    "Unable to acquire JDBC Connection: HikariPool-1 - Connection is not available, "
                        + "request timed out after 10000ms");
                case "too-large" -> new MaxUploadSizeExceededException(DataSize.ofMegabytes(25).toBytes());
                default -> new IllegalStateException("could not execute statement [ERROR: null value in column "
                    + "\"password_hash\" violates not-null constraint] [insert into users ...]; SQL [n/a]");
            };
        }
    }

    private static AppProperties properties() {
        AppProperties props = mock(AppProperties.class, RETURNS_DEEP_STUBS);
        when(props.knowledgeBase().maxFileSize()).thenReturn(DataSize.ofMegabytes(10));
        return props;
    }
}
