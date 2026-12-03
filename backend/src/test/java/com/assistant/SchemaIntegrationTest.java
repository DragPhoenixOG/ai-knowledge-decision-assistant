package com.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.assistant.knowledgebase.Chunk;
import com.assistant.knowledgebase.ChunkRepository;
import com.assistant.knowledgebase.Document;
import com.assistant.knowledgebase.DocumentRepository;
import com.assistant.pipeline.QaLog;
import com.assistant.pipeline.QaLogRepository;
import com.assistant.pipeline.QaOutcome;
import com.assistant.pipeline.UsageEvent;
import com.assistant.pipeline.UsageEventRepository;
import com.assistant.pipeline.UsageEventType;
import com.assistant.tenant.Assistant;
import com.assistant.tenant.AssistantRepository;
import com.assistant.tenant.Organization;
import com.assistant.tenant.OrganizationRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

/**
 * Checks the Flyway schema against the JPA mappings on a real Postgres + pgvector.
 * Each test runs in a transaction that is rolled back, so nothing is left behind.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SchemaIntegrationTest {

    @Autowired private OrganizationRepository organizations;
    @Autowired private AssistantRepository assistants;
    @Autowired private DocumentRepository documents;
    @Autowired private ChunkRepository chunks;
    @Autowired private UsageEventRepository usageEvents;
    @Autowired private QaLogRepository qaLogs;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void pgvectorExtensionIsEnabledByMigration() {
        Integer count = jdbc.queryForObject(
            "SELECT count(*) FROM pg_extension WHERE extname = 'vector'", Integer.class);
        assertThat(count).isEqualTo(1);
    }

    @Test
    void everyEntityRoundTripsIncludingVectorAndJson() {
        Organization org = organizations.saveAndFlush(newOrg());
        Assistant assistant = assistants.saveAndFlush(new Assistant(org.getId(), randomToken()));
        Document doc = documents.saveAndFlush(new Document(org.getId(), "Scholarship_Rules.pdf", 4, 52_000));

        float[] embedding = new float[Chunk.EMBEDDING_DIMENSIONS];
        embedding[0] = 0.25f;
        embedding[1023] = -0.5f;
        Chunk chunk = chunks.saveAndFlush(
            new Chunk(doc.getId(), org.getId(), 0, 2, "Merit scholarship requires GPA 7.5.", 9, embedding));

        usageEvents.saveAndFlush(new UsageEvent(org.getId(), UsageEventType.QUESTION_ASKED));
        QaLog log = qaLogs.saveAndFlush(new QaLog(org.getId(), assistant.getId(), "Am I eligible?",
            "{\"questionType\":\"multi-condition-decision\"}", "[{\"name\":\"merit_eligibility\"}]",
            "Yes.", "[{\"document\":\"Scholarship_Rules.pdf\",\"page\":2}]", QaOutcome.ANSWERED));

        chunks.flush();
        Chunk reloaded = chunks.findById(chunk.getId()).orElseThrow();
        assertThat(reloaded.getEmbedding()).hasSize(Chunk.EMBEDDING_DIMENSIONS);
        assertThat(reloaded.getEmbedding()[0]).isEqualTo(0.25f);
        assertThat(reloaded.getEmbedding()[1023]).isEqualTo(-0.5f);

        // The generated full-text column is populated by Postgres.
        Boolean matches = jdbc.queryForObject(
            "SELECT text_search @@ plainto_tsquery('english', 'scholarship') FROM chunks WHERE id = ?",
            Boolean.class, chunk.getId());
        assertThat(matches).isTrue();

        assertThat(assistants.findByToken(assistant.getToken())).isPresent();
        assertThat(documents.findByIdAndOrganizationId(doc.getId(), org.getId())).isPresent();
        assertThat(usageEvents.countByOrganizationIdAndEventType(org.getId(), UsageEventType.QUESTION_ASKED))
            .isEqualTo(1);
        assertThat(qaLogs.findById(log.getId()).orElseThrow().getDecompositionJson())
            .contains("multi-condition-decision");
    }

    @Test
    void documentLookupIsScopedToOwningOrganization() {
        Organization orgA = organizations.saveAndFlush(newOrg());
        Organization orgB = organizations.saveAndFlush(newOrg());
        Document docA = documents.saveAndFlush(new Document(orgA.getId(), "a.pdf", 1, 100));

        assertThat(documents.findByIdAndOrganizationId(docA.getId(), orgB.getId())).isEmpty();
    }

    @Test
    void chunkCannotBeFiledUnderAnotherOrganizationThanItsDocument() {
        Organization orgA = organizations.saveAndFlush(newOrg());
        Organization orgB = organizations.saveAndFlush(newOrg());
        Document docA = documents.saveAndFlush(new Document(orgA.getId(), "a.pdf", 1, 100));

        Chunk mislabelled = new Chunk(docA.getId(), orgB.getId(), 0, 1, "text", 1,
            new float[Chunk.EMBEDDING_DIMENSIONS]);

        assertThatThrownBy(() -> chunks.saveAndFlush(mislabelled))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    private static Organization newOrg() {
        String suffix = UUID.randomUUID().toString();
        return new Organization("Org " + suffix, "org-" + suffix + "@example.test", "$2a$10$notarealhash");
    }

    private static String randomToken() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
