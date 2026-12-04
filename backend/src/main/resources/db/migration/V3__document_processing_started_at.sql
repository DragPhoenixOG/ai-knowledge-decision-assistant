-- When the document's current processing attempt began: at upload, and again on each retry.
-- The stale-processing sweeper measures from here, so a retried old document isn't failed
-- because of its original upload time.
ALTER TABLE documents ADD COLUMN processing_started_at TIMESTAMPTZ NOT NULL DEFAULT now();

UPDATE documents SET processing_started_at = uploaded_at;
