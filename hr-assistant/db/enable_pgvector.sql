-- One-time step for an EXISTING assistant-db volume (bootstrap.sql only runs on an empty one).
-- Run as assistant_admin, inside ai_assistant_db; the app role ai_assistant stays without superuser rights.
CREATE EXTENSION IF NOT EXISTS vector;
