-- Phase 4: what the assistant remembers of one employee's current chat. One small row per employee.
-- Touches no other table, so the saved conversations are not involved. It runs on PostgreSQL and on H2 (unit tests).
CREATE TABLE chat_memory (
    -- From the verified login; not a foreign key, because employees live in Horilla.
    horilla_employee_id integer PRIMARY KEY,
    state               text NOT NULL,
    summary             text NOT NULL,
    -- Messages up to this id are never sent to Claude.
    starts_after        bigint NOT NULL,
    -- The last message already in the notes.
    noted_to            bigint NOT NULL,
    -- Goes up when the chat is forgotten: late work for the old chat comes to nothing.
    epoch               integer NOT NULL,
    -- Goes up with every update of the notes: two updates at once cannot overwrite each other.
    version             integer NOT NULL,
    last_active         timestamp with time zone NOT NULL,
    -- The app keeps below these; the table refuses anything that grows past them.
    CONSTRAINT ck_chat_memory_state CHECK (octet_length(state) <= 2000),
    CONSTRAINT ck_chat_memory_summary CHECK (char_length(summary) <= 600)
);
