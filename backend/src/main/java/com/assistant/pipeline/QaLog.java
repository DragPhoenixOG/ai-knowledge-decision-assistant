package com.assistant.pipeline;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Audit record of one /api/ask call. The decomposition (LLM output) and the decisions
 * (rule-engine output) are stored separately so a single row shows what each half of the
 * pipeline contributed.
 */
@Entity
@Table(name = "qa_log")
public class QaLog {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Column(name = "assistant_id", nullable = false, updatable = false)
    private UUID assistantId;

    @Column(nullable = false, columnDefinition = "text")
    private String question;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "decomposition_json")
    private String decompositionJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "decisions_json")
    private String decisionsJson;

    @Column(columnDefinition = "text")
    private String answer;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "references_json")
    private String referencesJson;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private QaOutcome outcome;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected QaLog() {
    }

    public QaLog(UUID organizationId, UUID assistantId, String question, String decompositionJson,
                 String decisionsJson, String answer, String referencesJson, QaOutcome outcome) {
        this.organizationId = organizationId;
        this.assistantId = assistantId;
        this.question = question;
        this.decompositionJson = decompositionJson;
        this.decisionsJson = decisionsJson;
        this.answer = answer;
        this.referencesJson = referencesJson;
        this.outcome = outcome;
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getAssistantId() { return assistantId; }
    public String getQuestion() { return question; }
    public String getDecompositionJson() { return decompositionJson; }
    public String getDecisionsJson() { return decisionsJson; }
    public String getAnswer() { return answer; }
    public String getReferencesJson() { return referencesJson; }
    public QaOutcome getOutcome() { return outcome; }
    public Instant getCreatedAt() { return createdAt; }
}
