package com.assistant.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.assistant.config.AppProperties;
import com.assistant.tenant.Assistant;
import com.assistant.tenant.AssistantRepository;
import com.assistant.tenant.Organization;
import com.assistant.tenant.OrganizationRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * Phase 2 acceptance: two organizations register and log in, and each JWT only ever sees
 * its own organization's data. Runs through the real security filter chain; every test is
 * rolled back.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AuthAndTenantIsolationIntegrationTest {

    private static final String PASSWORD = "correct-horse-battery";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private OrganizationRepository organizations;
    @Autowired private AssistantRepository assistants;
    @Autowired private JwtEncoder appJwtEncoder;
    @Autowired private AppProperties props;

    @Test
    void registerCreatesOrganizationWithHashedPasswordAndRandomAssistantToken() throws Exception {
        UUID orgA = registerAndGetOrgId("Acme University", uniqueEmail());
        UUID orgB = registerAndGetOrgId("Globex HR", uniqueEmail());

        Organization a = organizations.findById(orgA).orElseThrow();
        assertThat(a.getPasswordHash()).startsWith("$2").doesNotContain(PASSWORD);

        Assistant assistantA = assistants.findByOrganizationId(orgA).orElseThrow();
        Assistant assistantB = assistants.findByOrganizationId(orgB).orElseThrow();
        assertThat(assistantA.getToken()).startsWith("ast_").hasSize(47);
        assertThat(assistantA.getToken()).isNotEqualTo(assistantB.getToken());
    }

    @Test
    void eachOrganizationsJwtOnlySeesItsOwnAccount() throws Exception {
        String emailA = uniqueEmail();
        String emailB = uniqueEmail();
        UUID orgA = registerAndGetOrgId("Acme University", emailA);
        UUID orgB = registerAndGetOrgId("Globex HR", emailB);

        String jwtA = login(emailA);
        String jwtB = login(emailB);

        me(jwtA).andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(orgA.toString()))
            .andExpect(jsonPath("$.name").value("Acme University"))
            .andExpect(jsonPath("$.email").value(emailA));
        me(jwtB).andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(orgB.toString()))
            .andExpect(jsonPath("$.email").value(emailB));

        // An org id smuggled into the request is ignored: the JWT alone decides the tenant.
        mvc.perform(get("/api/dashboard/me").param("organizationId", orgB.toString())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(orgA.toString()));
    }

    @Test
    void dashboardRejectsMissingForgedExpiredAndAssistantTokens() throws Exception {
        String email = uniqueEmail();
        UUID orgId = registerAndGetOrgId("Acme University", email);
        String assistantToken = assistants.findByOrganizationId(orgId).orElseThrow().getToken();

        mvc.perform(get("/api/dashboard/me"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
        me("not-a-jwt").andExpect(status().isUnauthorized());
        me(assistantToken).andExpect(status().isUnauthorized());

        // Correct claims for a real org, but signed with a different key.
        JwtEncoder attackerEncoder = new NimbusJwtEncoder(new ImmutableSecret<>(new SecretKeySpec(
            "an-attacker-chosen-secret-of-32-bytes-or-more".getBytes(StandardCharsets.UTF_8), "HmacSHA256")));
        me(sign(attackerEncoder, orgId, Instant.now().plusSeconds(3600))).andExpect(status().isUnauthorized());

        // Signed with the real key, but expired.
        me(sign(appJwtEncoder, orgId, Instant.now().minusSeconds(3600))).andExpect(status().isUnauthorized());

        // Public routes ignore Authorization headers entirely, even bogus ones.
        mvc.perform(post("/api/auth/login").header(HttpHeaders.AUTHORIZATION, "Bearer garbage")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
            .andExpect(status().isOk());
    }

    @Test
    void loginFailsIdenticallyForUnknownEmailAndWrongPassword() throws Exception {
        String email = uniqueEmail();
        registerAndGetOrgId("Acme University", email);

        for (Map<String, String> body : new Map[] {
                Map.of("email", email, "password", "wrong-password"),
                Map.of("email", uniqueEmail(), "password", PASSWORD)}) {
            mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(body)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.message").value("Email or password is incorrect."));
        }
    }

    @Test
    void registerRejectsDuplicateEmailAndInvalidInput() throws Exception {
        String email = uniqueEmail();
        registerAndGetOrgId("Acme University", email);

        register("Another Org", email.toUpperCase(), PASSWORD)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.error").value("EMAIL_ALREADY_REGISTERED"));

        register("Org", "not-an-email", "short")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
    }

    // ---------------------------------------------------------------- helpers

    private ResultActions register(String orgName, String email, String password) throws Exception {
        return mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(
                Map.of("organizationName", orgName, "email", email, "password", password))));
    }

    private UUID registerAndGetOrgId(String orgName, String email) throws Exception {
        String body = register(orgName, email, PASSWORD)
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.accessToken").isNotEmpty())
            .andReturn().getResponse().getContentAsString();
        return UUID.fromString(json.readTree(body).path("organization").path("id").asText());
    }

    private String login(String email) throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        JsonNode node = json.readTree(body);
        assertThat(node.path("tokenType").asText()).isEqualTo("Bearer");
        return node.path("accessToken").asText();
    }

    private ResultActions me(String bearerToken) throws Exception {
        return mvc.perform(get("/api/dashboard/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken));
    }

    private String sign(JwtEncoder encoder, UUID orgId, Instant expiresAt) {
        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer(props.jwt().issuer())
            .subject(orgId.toString())
            .issuedAt(expiresAt.minusSeconds(7200))
            .expiresAt(expiresAt)
            .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
            .getTokenValue();
    }

    private static String uniqueEmail() {
        return "org-" + UUID.randomUUID() + "@example.test";
    }
}
