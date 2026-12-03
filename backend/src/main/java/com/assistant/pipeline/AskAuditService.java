package com.assistant.pipeline;

import com.assistant.decision.DecisionResult;
import com.assistant.llm.Decomposition;
import com.assistant.pipeline.AskDtos.Reference;
import com.assistant.tenant.ResolvedAssistant;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Writes the audit trail of {@code /api/ask}: {@code usage_events} for the dashboard's counts
 * and one {@code qa_log} row per question.
 *
 * <p>The qa_log row keeps the two halves of the pipeline apart: {@code decomposition_json}
 * is what LLM call #1 produced (question type, intent, extracted facts, decisions requested)
 * and {@code decisions_json} is what the rule engine produced (one result per decision, with
 * the rule that fired). A null column means that stage never ran, which is different from an
 * empty array (the stage ran and had nothing to do).
 *
 * <p>Each write is its own short transaction, outside the LLM calls, so no database
 * connection is held while Bedrock is thinking. Writing is best-effort: a failed audit write
 * is logged, never turned into an error for a visitor who already has their answer.
 */
@Service
public class AskAuditService {

    private static final Logger log = LoggerFactory.getLogger(AskAuditService.class);

    private final QaLogRepository qaLogs;
    private final UsageEventRepository usageEvents;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;

    public AskAuditService(QaLogRepository qaLogs, UsageEventRepository usageEvents, ObjectMapper json,
                           TransactionTemplate transaction) {
        this.qaLogs = qaLogs;
        this.usageEvents = usageEvents;
        this.json = json;
        this.transaction = transaction;
    }

    /** A valid question for a valid assistant has arrived. */
    public void questionAsked(UUID organizationId) {
        try {
            usageEvents.save(new UsageEvent(organizationId, UsageEventType.QUESTION_ASKED));
        } catch (RuntimeException e) {
            log.error("Could not record QUESTION_ASKED for organization {}", organizationId, e);
        }
    }

    /**
     * How the question ended.
     *
     * @param decomposition null if LLM call #1 never ran
     * @param decisions     null if the decision step never ran
     * @param answer        the text the visitor saw; null if the pipeline failed
     */
    public void questionFinished(ResolvedAssistant assistant, String question, Decomposition decomposition,
                                 List<DecisionResult> decisions, String answer, List<Reference> references,
                                 UsageEventType outcome) {
        if (outcome == UsageEventType.QUESTION_ASKED) {
            throw new IllegalArgumentException("outcome must be ANSWERED or UNABLE_TO_ANSWER");
        }
        try {
            QaLog row = new QaLog(assistant.organizationId(), assistant.assistantId(), question,
                toJson(decomposition), toJson(decisions), answer, toJson(references));
            transaction.executeWithoutResult(status -> {
                qaLogs.save(row);
                usageEvents.save(new UsageEvent(assistant.organizationId(), outcome));
            });
        } catch (RuntimeException e) {
            log.error("Could not record the {} outcome for organization {}", outcome, assistant.organizationId(), e);
        }
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize " + value.getClass().getSimpleName(), e);
        }
    }
}
