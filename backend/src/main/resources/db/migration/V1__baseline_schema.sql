-- =============================================================================
-- V1: baseline schema
--
-- Tenant-isolation rules baked into the schema (defense in depth):
--   * Every table holding org-scoped data carries organization_id directly, even
--     where it is reachable through a join, so every query can filter on it.
--   * Denormalized organization_id columns are pinned to their parent's
--     organization_id with composite foreign keys. A chunk can therefore never be
--     stored under a different organization than the document it came from, and a
--     qa_log row can never point at another organization's assistant.
--   * Primary keys are random UUIDs, so ids exposed in URLs are not guessable.
-- =============================================================================

-- Neon ships pgvector but it must be enabled once per database. This runs before any
-- table uses the `vector` type, so a fresh database bootstraps itself.
CREATE EXTENSION IF NOT EXISTS vector;

-- -----------------------------------------------------------------------------
-- Organizations: the tenants. One row per signed-up organization account.
-- -----------------------------------------------------------------------------
CREATE TABLE organizations (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    name          VARCHAR(200) NOT NULL,
    email         VARCHAR(320) NOT NULL,   -- stored lower-cased by the application
    password_hash VARCHAR(100) NOT NULL,   -- bcrypt
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_organizations_email UNIQUE (email)
);

-- -----------------------------------------------------------------------------
-- Assistants: the public-facing secret token lives here, separate from the org id,
-- so a leaked token can be rotated in place (regenerated_at) without touching the
-- organization row. One assistant per organization.
-- -----------------------------------------------------------------------------
CREATE TABLE assistants (
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id UUID        NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    token           VARCHAR(64) NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    regenerated_at  TIMESTAMPTZ,
    CONSTRAINT uq_assistants_token        UNIQUE (token),
    CONSTRAINT uq_assistants_organization UNIQUE (organization_id),
    CONSTRAINT uq_assistants_id_org       UNIQUE (id, organization_id)  -- target of composite FK
);

-- -----------------------------------------------------------------------------
-- Documents: uploaded PDFs. The raw file is stored outside the database, at a path
-- derived from (organization_id, id).
-- -----------------------------------------------------------------------------
CREATE TABLE documents (
    id              UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id UUID         NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    filename        VARCHAR(255) NOT NULL,
    page_count      INTEGER,
    size_bytes      BIGINT       NOT NULL,
    status          VARCHAR(20)  NOT NULL,
    error_message   TEXT,                   -- reason shown in the dashboard when status = FAILED
    uploaded_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_documents_status CHECK (status IN ('PROCESSING', 'READY', 'FAILED')),
    CONSTRAINT uq_documents_id_org UNIQUE (id, organization_id)     -- target of composite FK
);

CREATE INDEX ix_documents_org_uploaded ON documents (organization_id, uploaded_at DESC);

-- -----------------------------------------------------------------------------
-- Chunks: retrievable pieces of document text with their embedding.
--   embedding   - Titan Text Embeddings v2 output (1024 dimensions by default)
--   text_search - generated full-text vector for the keyword half of hybrid search
-- -----------------------------------------------------------------------------
CREATE TABLE chunks (
    id              UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    document_id     UUID         NOT NULL,
    organization_id UUID         NOT NULL,
    chunk_index     INTEGER      NOT NULL,  -- order of the chunk within its document
    page_number     INTEGER      NOT NULL,  -- 1-based page the chunk starts on
    chunk_text      TEXT         NOT NULL,
    token_count     INTEGER      NOT NULL,
    embedding       vector(1024) NOT NULL,
    text_search     tsvector     GENERATED ALWAYS AS (to_tsvector('english', chunk_text)) STORED,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT fk_chunks_document_same_org FOREIGN KEY (document_id, organization_id)
        REFERENCES documents (id, organization_id) ON DELETE CASCADE,
    CONSTRAINT uq_chunks_document_index UNIQUE (document_id, chunk_index)
);

-- Every retrieval query filters on organization_id first.
CREATE INDEX ix_chunks_org ON chunks (organization_id);
CREATE INDEX ix_chunks_text_search ON chunks USING GIN (text_search);
-- No approximate (HNSW/IVFFlat) vector index yet: one organization holds at most
-- 10 documents x 20 pages, so an exact cosine scan over that organization's rows is
-- fast and has perfect recall. Revisited in the retrieval phase.

-- -----------------------------------------------------------------------------
-- Usage events: counters for the dashboard's Usage page.
-- -----------------------------------------------------------------------------
CREATE TABLE usage_events (
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id UUID        NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    event_type      VARCHAR(30) NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_usage_events_type CHECK (event_type IN ('QUESTION_ASKED', 'ANSWERED', 'UNABLE_TO_ANSWER'))
);

CREATE INDEX ix_usage_events_org_type ON usage_events (organization_id, event_type, created_at);

-- -----------------------------------------------------------------------------
-- QA log: one row per answered question, recording what each pipeline stage
-- produced (LLM decomposition vs. rule-engine decisions) for debugging and the demo.
-- -----------------------------------------------------------------------------
CREATE TABLE qa_log (
    id                 UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id    UUID        NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    assistant_id       UUID        NOT NULL,
    question           TEXT        NOT NULL,
    decomposition_json JSONB,      -- output of LLM call #1
    decisions_json     JSONB,      -- output of the System 1 rule engine
    answer             TEXT,
    references_json    JSONB,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT fk_qa_log_assistant_same_org FOREIGN KEY (assistant_id, organization_id)
        REFERENCES assistants (id, organization_id) ON DELETE CASCADE
);

CREATE INDEX ix_qa_log_org_created ON qa_log (organization_id, created_at DESC);
