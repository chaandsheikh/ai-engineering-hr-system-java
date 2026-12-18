-- Phase 3: policy documents, their search chunks and the audit trail. PostgreSQL only (pgvector, arrays, full text),
-- so this file sits in db/migration/postgresql: the unit tests run V1 alone on H2.
-- The pgvector extension can only be created by the database admin (db/enable_pgvector.sql, or bootstrap.sql on a new volume).
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'vector') THEN
        RAISE EXCEPTION 'The pgvector extension is missing. Run db/enable_pgvector.sql as assistant_admin (README.md, Database), then start again.';
    END IF;
END
$$;

CREATE TABLE policy_document (
    id              uuid PRIMARY KEY,
    company_id      integer NOT NULL,
    company_name    text NOT NULL,
    status          varchar(16) NOT NULL,
    failure         text,
    file_name       text NOT NULL,
    file_kind       varchar(8) NOT NULL,
    sha256          varchar(64) NOT NULL,
    attempts        integer NOT NULL,
    reindex         boolean NOT NULL,
    warnings        text[] NOT NULL,
    suggested       jsonb NOT NULL,
    doc_key         text,
    title           text,
    version         text,
    effective_from  date,
    effective_to    date,
    offices         text[] NOT NULL,
    contract_types  text[] NOT NULL,
    audience        varchar(8) NOT NULL,
    superseded_from date,
    superseded_by   uuid REFERENCES policy_document (id) ON DELETE SET NULL,
    embedding_model text,
    uploaded_by     integer NOT NULL,
    created_at      timestamp with time zone NOT NULL,
    updated_at      timestamp with time zone NOT NULL,
    CONSTRAINT uq_policy_document_file UNIQUE (company_id, sha256),
    CONSTRAINT ck_policy_document_status CHECK (status IN ('processing', 'ready', 'published', 'withdrawn', 'failed')),
    CONSTRAINT ck_policy_document_audience CHECK (audience IN ('all', 'hr')),
    -- A published document always has the details a publisher confirmed.
    CONSTRAINT ck_policy_document_published CHECK (status <> 'published' OR (doc_key IS NOT NULL
        AND title IS NOT NULL AND version IS NOT NULL AND effective_from IS NOT NULL AND embedding_model IS NOT NULL))
);

CREATE TABLE policy_chunk (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    document_id uuid NOT NULL REFERENCES policy_document (id) ON DELETE CASCADE,
    position    integer NOT NULL,
    section     text,
    title       text NOT NULL,
    path        text NOT NULL,
    text        text NOT NULL,
    page        integer,
    offices     text[] NOT NULL,
    suspicious  boolean NOT NULL,
    embedding   vector(384) NOT NULL,
    search      tsvector GENERATED ALWAYS AS (to_tsvector('english', path || ' ' || text)) STORED
);
CREATE INDEX ix_policy_chunk_document ON policy_chunk (document_id);
CREATE INDEX ix_policy_chunk_search ON policy_chunk USING gin (search);

CREATE TABLE policy_audit (
    id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at                  timestamp with time zone NOT NULL,
    horilla_employee_id integer NOT NULL,
    action              varchar(24) NOT NULL,
    -- No foreign key: the trail outlives the document.
    document_id         uuid NOT NULL,
    company_id          integer NOT NULL,
    document            text NOT NULL
);
CREATE INDEX ix_policy_audit_document ON policy_audit (document_id, at);
