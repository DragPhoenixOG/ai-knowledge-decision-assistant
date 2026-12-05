package com.assistant.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.assistant.auth.AuthDtos.AuthResponse;
import com.assistant.auth.AuthDtos.RegisterRequest;
import com.assistant.auth.AuthService;
import com.assistant.support.FakeAiConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * Assistant URL + embed code, token rotation (old token dead at once),
 * the public token-checked endpoints, and the widget script being served. Rolled back.
 */
@SpringBootTest(properties = {
    "app.base-url=https://app.example.test",
    "app.api-base-url=https://api.example.test"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FakeAiConfig.class)
@Transactional
class AssistantIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private AuthService authService;

    @Test
    void dashboardReturnsTokenPublicUrlAndReadyToPasteEmbedCode() throws Exception {
        AuthResponse org = register("Acme <University>");

        JsonNode assistant = getAssistant(org.accessToken());
        String token = assistant.path("token").asText();

        assertThat(token).startsWith("ast_");
        assertThat(assistant.path("publicUrl").asText()).isEqualTo("https://app.example.test/assistant/" + token);
        assertThat(assistant.path("embed").path("script").asText()).isEqualTo(
            "<script src=\"https://api.example.test/widget.js\" data-assistant-token=\"" + token + "\" async></script>");
        assertThat(assistant.path("embed").path("iframe").asText())
            .contains("src=\"https://app.example.test/assistant/" + token + "\"")
            .contains("title=\"Acme &lt;University&gt; assistant\"");   // org name is HTML-escaped
        assertThat(assistant.path("regeneratedAt").isNull()).isTrue();
    }

    @Test
    void regeneratingKillsTheOldTokenImmediatelyAndOnlyForThatOrg() throws Exception {
        AuthResponse orgA = register("Acme University");
        AuthResponse orgB = register("Globex HR");
        String oldToken = getAssistant(orgA.accessToken()).path("token").asText();
        String tokenB = getAssistant(orgB.accessToken()).path("token").asText();
        ask(oldToken, "Hello?").andExpect(status().isOk());

        JsonNode regenerated = json.readTree(mvc.perform(post("/api/dashboard/assistant/regenerate")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + orgA.accessToken()))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());
        String newToken = regenerated.path("token").asText();

        assertThat(newToken).startsWith("ast_").isNotEqualTo(oldToken);
        assertThat(regenerated.path("regeneratedAt").isNull()).isFalse();
        assertThat(regenerated.path("embed").path("script").asText()).contains(newToken);

        // Old token: rejected straight away, with the same generic error as a token that never existed.
        String neverExisted = "ast_" + UUID.randomUUID().toString().replace("-", "");
        for (String dead : new String[] {oldToken, neverExisted}) {
            ask(dead, "Hello?")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("INVALID_ASSISTANT_TOKEN"))
                .andExpect(jsonPath("$.message").value(AssistantService.INVALID_TOKEN_MESSAGE));
            mvc.perform(get("/api/public/assistants/" + dead)).andExpect(status().isUnauthorized());
        }

        // New token works (this org has no documents yet, so: not in the knowledge base); org B untouched.
        ask(newToken, "What are your opening hours?").andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("NOT_IN_KNOWLEDGE_BASE"));
        mvc.perform(get("/api/public/assistants/" + newToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.organizationName").value("Acme University"));
        assertThat(getAssistant(orgB.accessToken()).path("token").asText()).isEqualTo(tokenB);
        ask(tokenB, "Hello?").andExpect(status().isOk());
    }

    @Test
    void askValidatesTokenFirstThenQuestion() throws Exception {
        String token = getAssistant(register("Acme University").accessToken()).path("token").asText();

        ask(null, "What is the attendance policy?").andExpect(status().isUnauthorized());
        ask(token, "   ")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("EMPTY_QUESTION"));
        ask(token, "x".repeat(1001))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("QUESTION_TOO_LONG"));
        ask(token, "What is the attendance policy?")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.answer").isNotEmpty())
            .andExpect(jsonPath("$.references").isArray())
            .andExpect(jsonPath("$.decisionsUsed").isArray());
    }

    @Test
    void widgetScriptIsServedPubliclyAsJavaScript() throws Exception {
        mvc.perform(get("/widget.js"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CONTENT_TYPE, org.hamcrest.Matchers.containsString("javascript")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("data-assistant-token")));
    }

    // ---------------------------------------------------------------- helpers

    private AuthResponse register(String name) {
        return authService.register(new RegisterRequest(
            name, "assistant-" + UUID.randomUUID() + "@example.test", "a-long-test-password"));
    }

    private JsonNode getAssistant(String jwt) throws Exception {
        return json.readTree(mvc.perform(get("/api/dashboard/assistant").header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());
    }

    private ResultActions ask(String token, String question) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assistantToken", token);
        body.put("question", question);
        return mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }
}
