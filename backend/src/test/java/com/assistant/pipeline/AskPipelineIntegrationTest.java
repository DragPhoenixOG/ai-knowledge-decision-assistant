package com.assistant.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.assistant.auth.AuthDtos.AuthResponse;
import com.assistant.auth.AuthDtos.RegisterRequest;
import com.assistant.auth.AuthService;
import com.assistant.config.AppProperties;
import com.assistant.config.CitedPageProperties;
import com.assistant.knowledgebase.DocumentStorage;
import com.assistant.knowledgebase.PublicDocumentLinks;
import com.assistant.llm.LlmClient;
import com.assistant.llm.ConversationTurn;
import com.assistant.llm.QuestionType;
import com.assistant.support.FakeAiConfig;
import com.assistant.support.FakeLlmClient;
import com.assistant.support.TestPdfs;
import com.assistant.tenant.AssistantService;
import com.assistant.tenant.OrganizationRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The question pipeline through {@code POST /api/ask}: real PDF upload, chunking and
 * tenant-scoped retrieval, the real rule engine, and the offline fakes standing in for
 * Titan and Claude. Checks the response and the audit trail (qa_log, usage_events).
 * Data is committed (the upload path commits) and removed after each test.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FakeAiConfig.class)
class AskPipelineIntegrationTest {

    private static final Path STORAGE_ROOT = createTempDir();

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.storage.root", STORAGE_ROOT::toString);
    }

    @Autowired private MockMvc mvc;
    @Autowired private DocumentStorage storage;
    @Autowired private AppProperties appProperties;
    @Autowired private CitedPageProperties citedPages;
    @Autowired private ObjectMapper json;
    @Autowired private AuthService authService;
    @Autowired private AssistantService assistantService;
    @Autowired private OrganizationRepository organizations;
    @Autowired private FakeLlmClient fakeLlm;
    @Autowired private QaLogRepository qaLogs;
    @Autowired private UsageEventRepository usageEvents;

    private final List<UUID> createdOrgs = new ArrayList<>();
    private AuthResponse acme;
    private AuthResponse globex;
    private UUID acmeId;
    private String acmeToken;

    @BeforeEach
    void twoOrganizationsWithTheirOwnDocuments() throws Exception {
        fakeLlm.reset();
        acme = register("Acme University");
        globex = register("Globex HR");
        acmeId = acme.organization().id();
        acmeToken = assistantService.getForOrganization(acmeId).token();

        upload(acme, "Attendance_Policy.pdf", List.of(
            "Library Rules. The library opens at 8am and closes at midnight on weekdays.",
            "Attendance Policy. Students must attend at least 75 percent of lectures in every course. "
                + "Students below 75 percent attendance may not sit the final exam."));
        upload(globex, "Leave_Policy.pdf", List.of(
            "Annual Leave. Every employee receives 25 days of paid annual leave per calendar year."));
    }

    @AfterEach
    void cleanUp() {
        fakeLlm.reset();
        organizations.deleteAllById(createdOrgs);
    }

    @Test
    void directInfoQuestionGetsAGroundedAnswerCitingTheUploadedPageAndNoDecisions() throws Exception {
        ask(acmeToken, "What share of lectures must students attend?")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("ANSWERED"))
            .andExpect(jsonPath("$.answer").value(Matchers.containsString("75 percent")))
            // The model's "(Attendance_Policy.pdf — Page 2)" becomes a numbered marker.
            .andExpect(jsonPath("$.answer").value(Matchers.endsWith(" [1]")))
            .andExpect(jsonPath("$.answer").value(Matchers.not(Matchers.containsString(".pdf"))))
            .andExpect(jsonPath("$.references.length()").value(1))
            .andExpect(jsonPath("$.references[0].number").value(1))
            .andExpect(jsonPath("$.references[0].document").value("Attendance_Policy.pdf"))
            .andExpect(jsonPath("$.references[0].title").value("Attendance Policy"))
            .andExpect(jsonPath("$.references[0].page").value(2))
            .andExpect(jsonPath("$.references[0].url").value(Matchers.allOf(
                Matchers.startsWith("http://localhost:8080/api/public/assistants/" + acmeToken + "/documents/"),
                Matchers.containsString("/pages/2?expires="),
                Matchers.containsString("&signature="))))
            .andExpect(jsonPath("$.decisionsUsed").isEmpty());

        assertThat(fakeLlm.understandCalls()).isEqualTo(1);
        assertThat(fakeLlm.answerCalls()).isEqualTo(1);
        assertThat(fakeLlm.lastDecomposition().questionType()).isEqualTo(QuestionType.DIRECT_INFO);
        assertThat(fakeLlm.lastDecomposition().decisions()).isEmpty();

        // Logged: the LLM ran, the decision step ran with nothing to do ("[]", not null).
        QaLog row = onlyQaLogRow();
        assertThat(json.readTree(row.getDecompositionJson()).path("questionType").asText()).isEqualTo("direct_info");
        assertThat(json.readTree(row.getDecisionsJson()).isEmpty()).isTrue();
        assertThat(row.getAnswer()).contains("75 percent");
        assertThat(json.readTree(row.getReferencesJson()).get(0).path("page").asInt()).isEqualTo(2);
        assertUsage(1, 1, 0);
    }

    @Test
    void theAnswerIsWrittenWhileTheQuestionIsStillBeingAnalysed() throws Exception {
        fakeLlm.understandWaitsForAnswer();

        ask(acmeToken, "What share of lectures must students attend?")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("ANSWERED"))
            .andExpect(jsonPath("$.answer").value(Matchers.containsString("75 percent")))
            .andExpect(jsonPath("$.decisionsUsed").isEmpty());

        assertThat(fakeLlm.answerStartedDuringUnderstand()).as("the answer call overlapped call #1").isTrue();
        assertThat(fakeLlm.answerDecisions()).as("one answer call, without decisions").containsExactly(List.of());
    }

    @Test
    void aFailedAnswerCallStartedEarlyIsAnLlmOutageForTheVisitor() throws Exception {
        fakeLlm.setFailingAnswers(true);

        ask(acmeToken, "What share of lectures must students attend?")
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.error").value("LLM_UNAVAILABLE"));

        assertThat(fakeLlm.understandCalls()).isEqualTo(1);
        assertThat(qaLogs.findTop20ByOrganizationIdOrderByCreatedAtDesc(acmeId)).singleElement()
            .satisfies(row -> {
                assertThat(row.getOutcome()).isEqualTo(QaOutcome.FAILED);
                assertThat(row.getDecompositionJson()).as("call #1 ran").isNotNull();
            });
    }

    @Test
    void multiConditionQuestionRunsUnderstandThenRulesThenAnswerAndLogsEachHalfSeparately() throws Exception {
        upload(acme, "Scholarship_Rules.pdf", List.of(
            "Scholarship Rules. This document describes the scholarships funded by Acme University.",
            "Merit Scholarship. Students in year 2 or above with a GPA of 7.5 or higher on the 10-point scale "
                + "are eligible for the Merit Scholarship. The Merit Scholarship cannot be combined with any other "
                + "university-funded scholarship, including the Sports Scholarship."));

        String question = "I'm a 3rd year student with a GPA of 8.2 and I already have a sports scholarship. "
            + "Am I eligible for the merit scholarship, and what are my chances?";
        String body = ask(acmeToken, question)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("ANSWERED"))
            .andExpect(jsonPath("$.references[0].document").value("Scholarship_Rules.pdf"))
            .andExpect(jsonPath("$.references[0].page").value(2))
            // System 1 results, in the order the decomposition asked for them.
            .andExpect(jsonPath("$.decisionsUsed.length()").value(3))
            .andExpect(jsonPath("$.decisionsUsed[0].name").value("merit_eligibility"))
            .andExpect(jsonPath("$.decisionsUsed[0].status").value("DECIDED"))
            .andExpect(jsonPath("$.decisionsUsed[0].value").value(false))
            .andExpect(jsonPath("$.decisionsUsed[0].rule").value("merit_eligibility.not_eligible"))
            .andExpect(jsonPath("$.decisionsUsed[0].reason").value(Matchers.containsString("Sports Scholarship")))
            .andExpect(jsonPath("$.decisionsUsed[1].name").value("policy_category"))
            .andExpect(jsonPath("$.decisionsUsed[1].value").value("FINANCIAL"))
            .andExpect(jsonPath("$.decisionsUsed[2].name").value("scholarship_strength"))
            .andExpect(jsonPath("$.decisionsUsed[2].value").value(66))
            .andReturn().getResponse().getContentAsString();
        assertThat(fakeLlm.understandCalls()).isEqualTo(1);
        // The answer started early without decisions is discarded: the visitor's answer is the
        // one written with System 1's results.
        List<String> requested = List.of("merit_eligibility", "policy_category", "scholarship_strength");
        assertThat(fakeLlm.answerDecisions()).contains(requested)
            .allSatisfy(names -> assertThat(names).isIn(List.of(), requested));
        assertThat(json.readTree(body).path("answer").asText())
            .contains("- merit_eligibility: false").contains("- scholarship_strength: 66");

        // The stored row: decomposition_json is the LLM's half, decisions_json the rule engine's.
        QaLog row = onlyQaLogRow();
        assertThat(row.getQuestion()).isEqualTo(question);
        assertThat(row.getAnswer()).isEqualTo(json.readTree(body).path("answer").asText());

        JsonNode decomposition = json.readTree(row.getDecompositionJson());
        assertThat(decomposition.path("questionType").asText()).isEqualTo("multi_condition_decision");
        assertThat(decomposition.path("facts").path("year").asInt()).isEqualTo(3);
        assertThat(decomposition.path("facts").path("gpa").asDouble()).isEqualTo(8.2);
        assertThat(decomposition.path("facts").path("has_sports_scholarship").asBoolean()).isTrue();
        assertThat(decomposition.path("decisions")).extracting(JsonNode::asText)
            .containsExactly("merit_eligibility", "policy_category", "scholarship_strength");
        assertThat(row.getDecompositionJson()).doesNotContain("DECIDED", "not_eligible", "FINANCIAL");

        JsonNode decisions = json.readTree(row.getDecisionsJson());
        assertThat(decisions).hasSize(3);
        assertThat(decisions).extracting(d -> d.path("rule").asText()).containsExactly(
            "merit_eligibility.not_eligible", "policy_category.financial", "scholarship_strength.score");
        assertThat(decisions.get(0).path("value").asBoolean()).isFalse();
        assertThat(decisions.get(0).path("factsUsed").path("hasSportsScholarship").asBoolean()).isTrue();
        assertThat(decisions.get(2).path("value").asInt()).isEqualTo(66);
        assertThat(row.getDecisionsJson()).doesNotContain("intent", "questionType");

        assertThat(json.readTree(row.getReferencesJson()).get(0).path("document").asText())
            .isEqualTo("Scholarship_Rules.pdf");
        assertUsage(1, 1, 0);
    }

    @Test
    void questionOnlyAnotherOrganizationCanAnswerIsNotFoundAndNeverReachesTheLlm() throws Exception {
        ask(acmeToken, "How many days of annual leave does an employee receive?")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("NOT_IN_KNOWLEDGE_BASE"))
            .andExpect(jsonPath("$.answer").value(Matchers.containsString("Acme University")))
            .andExpect(jsonPath("$.answer").value(Matchers.not(Matchers.containsString("25 days"))))
            .andExpect(jsonPath("$.references").isEmpty());

        assertThat(fakeLlm.understandCalls()).isZero();
        assertThat(fakeLlm.answerCalls()).isZero();

        // Logged as unable to answer; null columns = those stages never ran.
        QaLog row = onlyQaLogRow();
        assertThat(row.getDecompositionJson()).isNull();
        assertThat(row.getDecisionsJson()).isNull();
        assertThat(row.getAnswer()).contains("couldn't find the answer").contains("Acme University")
            .as("says what can be asked instead").contains("Attendance Policy");
        assertUsage(1, 0, 1);
    }

    @Test
    void aGreetingIsAnsweredWarmlyWithoutASearchTheLlmOrReferences() throws Exception {
        ask(acmeToken, "Hi there! 👋")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("ANSWERED"))
            .andExpect(jsonPath("$.answer").value(Matchers.startsWith("Hello, and welcome to Acme University!")))
            .andExpect(jsonPath("$.answer").value(Matchers.containsString("Attendance Policy")))
            .andExpect(jsonPath("$.references").isEmpty())
            .andExpect(jsonPath("$.decisionsUsed").isEmpty());

        ask(acmeToken, "thanks so much")
            .andExpect(jsonPath("$.answer").value(Matchers.startsWith("You're welcome!")))
            .andExpect(jsonPath("$.references").isEmpty());

        assertThat(fakeLlm.understandCalls()).isZero();
        assertThat(fakeLlm.answerCalls()).isZero();
        assertUsage(2, 2, 0);
    }

    @Test
    void modelSayingNotFoundOrFailingGivesACleanResponse() throws Exception {
        fakeLlm.answerWith(LlmClient.NOT_IN_KNOWLEDGE_BASE);
        ask(acmeToken, "What is the attendance policy for online courses?")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("NOT_IN_KNOWLEDGE_BASE"))
            .andExpect(jsonPath("$.references").isEmpty());

        fakeLlm.setFailing(true);
        ask(acmeToken, "What is the attendance policy?")
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.error").value("LLM_UNAVAILABLE"))
            .andExpect(jsonPath("$.message").value("The assistant is temporarily unavailable. Please try again in a moment."));

        // Both count as asked but not answered; the failed one has no answer in its row.
        assertUsage(2, 0, 2);
        List<QaLog> rows = qaLogs.findTop20ByOrganizationIdOrderByCreatedAtDesc(acmeId);
        assertThat(rows).extracting(QaLog::getAnswer).containsOnlyOnce((String) null);
        assertThat(rows).extracting(QaLog::getOutcome)
            .containsExactlyInAnyOrder(QaOutcome.FAILED, QaOutcome.NOT_IN_KNOWLEDGE_BASE);
        // The visitor isn't shown decisions without a grounded answer, but the log keeps what ran.
        assertThat(rows).filteredOn(r -> r.getAnswer() != null).singleElement()
            .satisfies(r -> assertThat(json.readTree(r.getDecisionsJson()).path(0).path("name").asText())
                .isEqualTo("policy_category"));
    }

    @Test
    void usagePageShowsOnlyTheOrganizationsOwnCountsAndQuestions() throws Exception {
        String globexToken = assistantService.getForOrganization(globex.organization().id()).token();
        ask(acmeToken, "What is the attendance policy?").andExpect(status().isOk());
        ask(acmeToken, "Where can I buy a parking permit?").andExpect(status().isOk());
        ask(globexToken, "How many days of annual leave does an employee receive?").andExpect(status().isOk());

        String today = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
        mvc.perform(get("/api/dashboard/usage").header(HttpHeaders.AUTHORIZATION, "Bearer " + acme.accessToken()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totals.questionsAsked").value(2))
            .andExpect(jsonPath("$.totals.answered").value(1))
            .andExpect(jsonPath("$.totals.unableToAnswer").value(1))
            .andExpect(jsonPath("$.days.length()").value(14))
            .andExpect(jsonPath("$.days[13].date").value(today))
            .andExpect(jsonPath("$.days[13].questionsAsked").value(2))
            .andExpect(jsonPath("$.days[0].questionsAsked").value(0))
            // Newest first.
            .andExpect(jsonPath("$.recentQuestions.length()").value(2))
            .andExpect(jsonPath("$.recentQuestions[0].question").value("Where can I buy a parking permit?"))
            .andExpect(jsonPath("$.recentQuestions[0].outcome").value("NOT_IN_KNOWLEDGE_BASE"))
            .andExpect(jsonPath("$.recentQuestions[0].references").isEmpty())
            .andExpect(jsonPath("$.recentQuestions[1].outcome").value("ANSWERED"))
            .andExpect(jsonPath("$.recentQuestions[1].references[0].document").value("Attendance_Policy.pdf"))
            .andExpect(jsonPath("$.recentQuestions[1].references[0].page").value(2));

        mvc.perform(get("/api/dashboard/usage").header(HttpHeaders.AUTHORIZATION, "Bearer " + globex.accessToken()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totals.questionsAsked").value(1))
            .andExpect(jsonPath("$.totals.answered").value(1))
            .andExpect(jsonPath("$.recentQuestions.length()").value(1))
            .andExpect(jsonPath("$.recentQuestions[0].question").value(Matchers.containsString("annual leave")));

        mvc.perform(get("/api/dashboard/usage")).andExpect(status().isUnauthorized());
    }

    @Test
    void usageQuestionsCanBeFilteredToTheUnansweredOnes() throws Exception {
        ask(acmeToken, "What is the attendance policy?").andExpect(status().isOk());
        ask(acmeToken, "Where can I buy a parking permit?").andExpect(status().isOk());
        fakeLlm.setFailing(true);
        ask(acmeToken, "What is the attendance policy?").andExpect(status().isServiceUnavailable());
        fakeLlm.setFailing(false);

        // Unanswered: not in the documents, and the AI failure, newest first. The totals still count everything.
        usage("?questions=UNANSWERED")
            .andExpect(jsonPath("$.questionFilter").value("UNANSWERED"))
            .andExpect(jsonPath("$.totals.questionsAsked").value(3))
            .andExpect(jsonPath("$.totals.unableToAnswer").value(2))
            .andExpect(jsonPath("$.recentQuestions[*].outcome").value(Matchers.contains("FAILED", "NOT_IN_KNOWLEDGE_BASE")))
            .andExpect(jsonPath("$.moreQuestions").value(false));
        usage("?questions=ANSWERED")
            .andExpect(jsonPath("$.recentQuestions[*].outcome").value(Matchers.contains("ANSWERED")));
        usage("")
            .andExpect(jsonPath("$.questionFilter").value("ALL"))
            .andExpect(jsonPath("$.recentQuestions.length()").value(3));

        // A smaller page says there is more.
        usage("?questions=UNANSWERED&limit=1")
            .andExpect(jsonPath("$.recentQuestions.length()").value(1))
            .andExpect(jsonPath("$.recentQuestions[0].outcome").value("FAILED"))
            .andExpect(jsonPath("$.moreQuestions").value(true));

        for (String invalid : List.of("?questions=SOMETIMES", "?limit=0", "?limit=101")) {
            mvc.perform(get("/api/dashboard/usage" + invalid).header(HttpHeaders.AUTHORIZATION, "Bearer " + acme.accessToken()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        }
    }

    private ResultActions usage(String query) throws Exception {
        return mvc.perform(get("/api/dashboard/usage" + query).header(HttpHeaders.AUTHORIZATION, "Bearer " + acme.accessToken()))
            .andExpect(status().isOk());
    }

    @Test
    void rejectedRequestsAreNotCountedAsQuestions() throws Exception {
        ask(acmeToken, "   ")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("EMPTY_QUESTION"));
        ask("not-a-real-token", "What is the attendance policy?")
            .andExpect(status().isUnauthorized());

        assertUsage(0, 0, 0);
        assertThat(qaLogs.findTop20ByOrganizationIdOrderByCreatedAtDesc(acmeId)).isEmpty();
        assertThat(fakeLlm.understandCalls()).isZero();
    }

    // ---------------------------------------------------------------- helpers

    private QaLog onlyQaLogRow() {
        List<QaLog> rows = qaLogs.findTop20ByOrganizationIdOrderByCreatedAtDesc(acmeId);
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    @Test
    void aFollowUpIsSearchedWithTheEarlierQuestionAndTheLlmSeesTheConversation() throws Exception {
        // On its own the follow-up matches nothing in the knowledge base.
        ask(acmeToken, "When does it open?")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("NOT_IN_KNOWLEDGE_BASE"));

        List<Map<String, String>> history = List.of(
            Map.of("question", "What are the attendance rules?", "answer", "At least 75 percent."),
            Map.of("question", "What are the library rules?", "answer", "x".repeat(3000)));
        ask(acmeToken, "When does it open?", history)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("ANSWERED"))
            .andExpect(jsonPath("$.references[0].document").value("Attendance_Policy.pdf"))
            .andExpect(jsonPath("$.references[0].page").value(1));

        assertThat(fakeLlm.lastHistory()).extracting(ConversationTurn::question)
            .containsExactly("What are the attendance rules?", "What are the library rules?");
        assertThat(fakeLlm.lastHistory().get(1).answer()).hasSize(2000 + " …".length());
        // Only the question itself is logged, not the conversation.
        assertThat(qaLogs.findTop20ByOrganizationIdOrderByCreatedAtDesc(acmeId)).extracting(QaLog::getQuestion)
            .containsOnly("When does it open?");
    }

    @Test
    void onlyTheLastThreeTurnsAreUsedAndMalformedOnesAreIgnored() throws Exception {
        List<Map<String, String>> history = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            history.add(Map.of("question", "Earlier question " + i));
        }
        history.add(Map.of("answer", "an answer without a question"));

        ask(acmeToken, "What share of lectures must students attend?", history)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("ANSWERED"));

        assertThat(fakeLlm.lastHistory()).extracting(ConversationTurn::question)
            .containsExactly("Earlier question 4", "Earlier question 5", "Earlier question 6");
        assertThat(fakeLlm.lastHistory()).extracting(ConversationTurn::answer).containsOnly("");
    }

    @Test
    void aReferenceLinkOpensOnlyTheCitedPageAndOnlyAsSigned() throws Exception {
        String body = ask(acmeToken, "What share of lectures must students attend?")
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String url = json.readTree(body).path("references").get(0).path("url").asText();
        String link = url.substring("http://localhost:8080".length());
        UUID documentId = UUID.fromString(link.replaceAll(".*/documents/([^/]+)/pages/.*", "$1"));

        // One page, the cited one: never the whole document.
        byte[] pdf = mvc.perform(get(link))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/pdf"))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                Matchers.allOf(Matchers.startsWith("inline"), Matchers.containsString("Attendance_Policy-page-2.pdf"))))
            .andReturn().getResponse().getContentAsByteArray();
        byte[] original = storage.read(acmeId, documentId);
        try (PDDocument served = Loader.loadPDF(pdf); PDDocument whole = Loader.loadPDF(original)) {
            assertThat(whole.getNumberOfPages()).isGreaterThan(1);
            assertThat(served.getNumberOfPages()).isEqualTo(1);
            PDFTextStripper page2 = new PDFTextStripper();
            page2.setStartPage(2);
            page2.setEndPage(2);
            assertThat(new PDFTextStripper().getText(served).strip()).isEqualTo(page2.getText(whole).strip());
        }

        // The signature covers the page, the document and the token: editing any of them is a 404,
        // the same as for a document that doesn't exist. The token alone opens nothing.
        String globexToken = assistantService.getForOrganization(globex.organization().id()).token();
        for (String edited : List.of(
                link.replace("/pages/2?", "/pages/1?"),
                link.replace(acmeToken, globexToken),
                link.replace(documentId.toString(), UUID.randomUUID().toString()),
                link.replaceAll("signature=[^&]+", "signature=forged"),
                link.substring(0, link.indexOf('?')))) {
            mvc.perform(get(edited))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("DOCUMENT_NOT_FOUND"));
        }
        // The old whole-document address no longer exists.
        mvc.perform(get(link.substring(0, link.indexOf("/pages/")))).andExpect(status().isNotFound());

        // A link stops working when it expires...
        PublicDocumentLinks lastWeek = new PublicDocumentLinks(appProperties, citedPages,
            Clock.offset(Clock.systemUTC(), Duration.ofDays(-7)));
        String expired = lastWeek.pageUrl(acmeToken, documentId, 2).substring("http://localhost:8080".length());
        mvc.perform(get(expired))
            .andExpect(status().isGone())
            .andExpect(jsonPath("$.error").value("LINK_EXPIRED"));

        // ...and when the assistant's token is replaced.
        assistantService.regenerate(acmeId);
        mvc.perform(get(link))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.error").value("INVALID_ASSISTANT_TOKEN"));
    }

    private void assertUsage(long asked, long answered, long unable) {
        assertThat(usageEvents.countByOrganizationIdAndEventType(acmeId, UsageEventType.QUESTION_ASKED))
            .as("QUESTION_ASKED").isEqualTo(asked);
        assertThat(usageEvents.countByOrganizationIdAndEventType(acmeId, UsageEventType.ANSWERED))
            .as("ANSWERED").isEqualTo(answered);
        assertThat(usageEvents.countByOrganizationIdAndEventType(acmeId, UsageEventType.UNABLE_TO_ANSWER))
            .as("UNABLE_TO_ANSWER").isEqualTo(unable);
    }

    private AuthResponse register(String name) {
        AuthResponse response = authService.register(new RegisterRequest(
            name, "pipeline-" + UUID.randomUUID() + "@example.test", "a-long-test-password"));
        createdOrgs.add(response.organization().id());
        return response;
    }

    private void upload(AuthResponse org, String filename, List<String> pages) throws Exception {
        mvc.perform(multipart("/api/dashboard/documents")
                .file(new MockMultipartFile("file", filename, "application/pdf", TestPdfs.pdf(pages)))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + org.accessToken()))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("READY"));
    }

    // ---------------------------------------------------------------- streaming: POST /api/ask/stream

    @Test
    void aStreamedAnswerArrivesWhileItIsWrittenAndEndsWithTheSameResponseAsAsk() throws Exception {
        fakeLlm.streamSlowly(Duration.ofMillis(60));

        List<Event> events = askStream(acmeToken, "What share of lectures must students attend?");

        Event done = events.get(events.size() - 1);
        assertThat(done.name()).isEqualTo("done");
        assertThat(done.data().path("outcome").asText()).isEqualTo("ANSWERED");
        String finalAnswer = done.data().path("answer").asText();
        assertThat(finalAnswer).contains("75 percent").endsWith(" [1]").doesNotContain(".pdf");
        assertThat(done.data().path("references").get(0).path("url").asText()).contains("/pages/2?expires=");

        List<JsonNode> updates = events.stream().filter(e -> e.name().equals("answer")).map(Event::data).toList();
        assertThat(updates).as("the answer arrived in several updates").hasSizeGreaterThan(3);
        assertThat(updates).allSatisfy(update -> {
            String text = update.path("text").asText();
            assertThat(finalAnswer).as("each update is the answer so far").startsWith(text);
            assertThat(text).doesNotContain(".pdf", "(Attendance");
        });
        assertThat(updates.get(0).path("references")).as("nothing cited yet").isEmpty();
        assertThat(updates).anySatisfy(update -> {
            assertThat(update.path("text").asText()).endsWith(" [1]");
            assertThat(update.path("references").get(0).path("number").asInt()).isEqualTo(1);
            assertThat(update.path("references").get(0).path("title").asText()).isEqualTo("Attendance Policy");
        });

        // Audited exactly like POST /api/ask.
        assertThat(qaLogs.findTop20ByOrganizationIdOrderByCreatedAtDesc(acmeId)).singleElement().satisfies(row -> {
            assertThat(row.getOutcome()).isEqualTo(QaOutcome.ANSWERED);
            assertThat(row.getAnswer()).isEqualTo(finalAnswer);
        });
        assertUsage(1, 1, 0);
    }

    @Test
    void aDecisionQuestionStreamsOnlyTheAnswerWrittenWithTheDecisions() throws Exception {
        upload(acme, "Scholarship_Rules.pdf", List.of(
            "Scholarship Rules. This document describes the scholarships funded by Acme University.",
            "Merit Scholarship. Students in year 2 or above with a GPA of 7.5 or higher on the 10-point scale "
                + "are eligible for the Merit Scholarship. The Merit Scholarship cannot be combined with any other "
                + "university-funded scholarship, including the Sports Scholarship."));
        fakeLlm.streamSlowly(Duration.ofMillis(20));

        List<Event> events = askStream(acmeToken, "I'm a 3rd year student with a GPA of 8.2 and I already have a "
            + "sports scholarship. Am I eligible for the merit scholarship, and what are my chances?");

        JsonNode done = events.get(events.size() - 1).data();
        assertThat(done.path("decisionsUsed")).hasSize(3);
        String finalAnswer = done.path("answer").asText();
        assertThat(finalAnswer).startsWith(FakeLlmClient.DECISIONS_ANSWER_PREFIX);
        // The early answer, written without the decisions, never shows: every update is a prefix of this one.
        assertThat(events).filteredOn(e -> e.name().equals("answer")).isNotEmpty()
            .allSatisfy(e -> assertThat(finalAnswer).startsWith(e.data().path("text").asText()));
    }

    @Test
    void whenTheDocumentsDontHaveTheAnswerNoTextIsStreamedOnlyTheNotFoundMessage() throws Exception {
        List<Event> nothingRelevant = askStream(acmeToken, "How many days of annual leave does an employee receive?");
        assertThat(nothingRelevant).extracting(Event::name).containsExactly("done");
        assertThat(nothingRelevant.get(0).data().path("outcome").asText()).isEqualTo("NOT_IN_KNOWLEDGE_BASE");

        fakeLlm.answerWith(LlmClient.NOT_IN_KNOWLEDGE_BASE);
        List<Event> modelSaysNo = askStream(acmeToken, "What share of lectures must students attend?");
        assertThat(modelSaysNo).as("the model's marker is never shown").extracting(Event::name).containsExactly("done");
        assertThat(modelSaysNo.get(0).data().path("outcome").asText()).isEqualTo("NOT_IN_KNOWLEDGE_BASE");
        assertThat(modelSaysNo.get(0).data().path("answer").asText()).contains("couldn't find the answer");
    }

    @Test
    void problemsFoundBeforeTheAnswerStartsAreOrdinaryJsonErrors() throws Exception {
        streamRequest("not-a-real-token", "When does the library open?")
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.error").value("INVALID_ASSISTANT_TOKEN"));
        streamRequest(acmeToken, "   ")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("EMPTY_QUESTION"));
        assertUsage(0, 0, 0);
    }

    @Test
    void anLlmOutageWhileStreamingEndsWithAnErrorEventAndIsAudited() throws Exception {
        fakeLlm.setFailing(true);

        List<Event> events = askStream(acmeToken, "What share of lectures must students attend?");

        assertThat(events).extracting(Event::name).containsExactly("error");
        assertThat(events.get(0).data().path("error").asText()).isEqualTo("LLM_UNAVAILABLE");
        assertThat(events.get(0).data().path("message").asText())
            .isEqualTo("The assistant is temporarily unavailable. Please try again in a moment.");
        assertThat(qaLogs.findTop20ByOrganizationIdOrderByCreatedAtDesc(acmeId)).singleElement()
            .satisfies(row -> assertThat(row.getOutcome()).isEqualTo(QaOutcome.FAILED));
    }

    /** One server-sent event: its name and JSON data. */
    private record Event(String name, JsonNode data) {
    }

    private ResultActions streamRequest(String token, String question) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assistantToken", token);
        body.put("question", question);
        return mvc.perform(post("/api/ask/stream").contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.TEXT_EVENT_STREAM, MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(body)));
    }

    /** Asks through the stream and returns its events once it has ended. */
    private List<Event> askStream(String token, String question) throws Exception {
        MvcResult result = streamRequest(token, question).andExpect(request().asyncStarted()).andReturn();
        result.getAsyncResult(20_000);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(result.getResponse().getContentType()).startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
        List<Event> events = new ArrayList<>();
        for (String block : result.getResponse().getContentAsString(StandardCharsets.UTF_8).split("\n\n")) {
            String name = null;
            StringBuilder data = new StringBuilder();
            for (String line : block.split("\n")) {
                if (line.startsWith("event:")) {
                    name = line.substring("event:".length()).strip();
                } else if (line.startsWith("data:")) {
                    data.append(line.substring("data:".length()));
                }
            }
            if (name != null) {
                events.add(new Event(name, json.readTree(data.toString())));
            }
        }
        return events;
    }

    private ResultActions ask(String token, String question) throws Exception {
        return ask(token, question, null);
    }

    private ResultActions ask(String token, String question, List<Map<String, String>> history) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assistantToken", token);
        body.put("question", question);
        if (history != null) {
            body.put("history", history);
        }
        return mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private static Path createTempDir() {
        try {
            return Files.createTempDirectory("ask-pipeline-test-storage");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
