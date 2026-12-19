-- Phase 7: the MCP sign-in and its audit, in ai_assistant_db only (docs/MCP.md). Touches no other table, and nothing in Horilla.
-- Times are seconds since 1970 (a number the code compares with its clock). Runs on PostgreSQL and on H2 (the unit tests).
CREATE TABLE mcp_client (
    client_id  varchar(64) PRIMARY KEY,
    info       text NOT NULL,
    created_at bigint NOT NULL
);
-- A sign-in request waiting for "Authorise access" (10 minutes).
CREATE TABLE mcp_pending (
    id         varchar(64) PRIMARY KEY,
    data       text NOT NULL,
    expires_at bigint NOT NULL
);
-- A one-time code after the click (5 minutes). Stored as a hash; the data inside is encrypted: it holds the Horilla token.
CREATE TABLE mcp_code (
    code_hash  varchar(64) PRIMARY KEY,
    data       text NOT NULL,
    expires_at bigint NOT NULL
);
-- One sign-in: our token as a SHA-256 hash, never as text; the person's Horilla token encrypted in data.
CREATE TABLE mcp_token (
    token_hash  varchar(64) PRIMARY KEY,
    client_id   varchar(64) NOT NULL,
    employee_id integer NOT NULL,
    data        text NOT NULL,
    resource    varchar(300) NOT NULL,
    scopes      varchar(200) NOT NULL,
    expires_at  bigint NOT NULL,
    revoked     boolean NOT NULL DEFAULT false
);
CREATE INDEX ix_mcp_token_employee ON mcp_token (employee_id);
-- One line per tool call: who, which tool, when, the outcome. No message text, no arguments, no token.
CREATE TABLE mcp_audit (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at          timestamp with time zone NOT NULL,
    employee_id integer,
    user_name   varchar(200),
    client_id   varchar(64),
    tool        varchar(64) NOT NULL,
    outcome     varchar(32) NOT NULL,
    ms          integer NOT NULL
);
CREATE INDEX ix_mcp_audit_at ON mcp_audit (at);
