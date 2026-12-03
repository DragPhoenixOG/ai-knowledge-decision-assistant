-- How each logged question ended, for the dashboard's "Recent questions" list.
-- ANSWERED, NOT_IN_KNOWLEDGE_BASE, or FAILED (a pipeline stage failed; answer is NULL).
ALTER TABLE qa_log ADD COLUMN outcome VARCHAR(30);

UPDATE qa_log SET outcome = CASE
    WHEN answer IS NULL THEN 'FAILED'
    WHEN references_json IS NULL OR references_json = '[]'::jsonb THEN 'NOT_IN_KNOWLEDGE_BASE'
    ELSE 'ANSWERED'
END;

ALTER TABLE qa_log ALTER COLUMN outcome SET NOT NULL;
ALTER TABLE qa_log ADD CONSTRAINT ck_qa_log_outcome
    CHECK (outcome IN ('ANSWERED', 'NOT_IN_KNOWLEDGE_BASE', 'FAILED'));
