# hr-assistant (Java)

The Spring Boot service behind Horilla's AI button. Horilla's bridge (`horilla-hr/ai_assistant`) calls it on the Docker
network; the browser never calls it, and the user's token never reaches the browser. It is the Java twin of the Python
assistant and keeps the same HTTP contract.

Java 25, Maven wrapper, Spring Boot 4.2.1, Spring AI 2.1.1 (Anthropic), Spring MVC, RestClient, Spring Data JPA,
Flyway, PostgreSQL. Package `org.studyeasy.hrassistant`. The prompts that build it are in
[`../docs/hr-assistant/prompts.md`](../docs/hr-assistant/prompts.md).

## Run it

```powershell
# 1. Horilla first (it creates the Docker network horilla-hr_default)
cd ..\horilla-hr
docker compose up -d

# 2. The assistant: its own PostgreSQL, a small speech container, and the Java app
cd ..\hr-assistant
copy .env.example .env     # edit it: ASSISTANT_SHARED_SECRET (32+ characters) and the two database passwords
docker compose up -d --build
```

Put the same `ASSISTANT_SHARED_SECRET` in `horilla-hr/.env`, then restart Horilla. Stop the Python assistant first if it runs:
it uses port 8100 and the name `hr-assistant` on Horilla's network too. This one is the Compose project `hr-assistant-java`,
so the two never share containers or volumes. Check: `docker compose ps` shows
`assistant-db` and `hr-assistant` healthy; sign in to http://localhost:8000 as `maya@northwind.example` /
`Northwind@2026`, click **AI** and ask "How many annual leave days do I have left?".

Without Docker: set the values in `.env` (the app reads it), point `HORILLA_BASE_URL` at `http://localhost:8000`, give
`ASSISTANT_DATABASE_URL` a PostgreSQL (`jdbc:postgresql://localhost:5432/ai_assistant_db`) and run `./mvnw spring-boot:run`.

## What runs where

| Container | Networks | Data |
|---|---|---|
| `assistant-db` (PostgreSQL 16 + pgvector) | `assistant` only (internal) | `ai_assistant_db` in volume `assistant-pgdata` |
| `speech` (Python, faster-whisper) | `assistant` only (internal: no internet) | none; the model is inside the image |
| `hr-assistant` (Java) | `assistant` and Horilla's network | none; Flyway creates the tables at start |

The key and the passwords come from `.env` (never committed). `bootstrap.sql` runs only on an empty database volume;
to start over, `docker compose down -v`.

## The HTTP contract (same as Python)

All `/v1` routes need the header `X-Assistant-Secret`, and `X-Horilla-Token` (the user's 5-minute Horilla token). Who is
asking is always what Horilla says for that token.

| Route | Does |
|---|---|
| `GET /health` | `{"status": "ok"}` |
| `POST /v1/chat` | `{"message"}` in; `{reply, intent, conversation_id, history_saved, route, tools_used}` out |
| `POST /v1/voice` | the recorded clip as the body (WebM, Ogg or MP4); `{outcome, transcript, reply, ...}` out |
| `GET /v1/conversations/current` | the caller's own latest conversation |
| `DELETE /v1/conversations/current` | Clear chat: deletes the caller's own history and what is remembered of it |
| `POST /v1/conversations/forget` | logout (Horilla calls it): forgets what is remembered of the caller's chat; the saved messages stay |
| `GET /v1/actions/cards` | the caller's open cards (Phase 6): their own request or cancel card, and a manager's card for each waiting request of the team |
| `POST /v1/actions/{thread}` | one answer to a card: `{card_id, hash, answer}` with `yes`, `no`, `approve` or `reject`; `{reply, outcome, card}` out |
| `GET/POST /v1/policies`, `GET /v1/policies/{id}`, `POST .../publish`, `.../reindex`, `.../withdraw`, `DELETE /v1/policies/{id}` | policy documents (Phase 3): each asks Horilla for the caller's `employee.add_policy` / `change_policy` / `delete_policy` first |

`/v1/chat` and `/v1/voice` also return `card` (Phase 6: the exact details of an action waiting for a yes, or `null`).
They also return `sources` (document, version, section, title) for policy answers. See [`docs/RAG.md`](docs/RAG.md).

Errors are `{"detail": ...}`: 401 not allowed or not signed in, 413 too large, 415 wrong format, 422 bad body, 503
Horilla or voice unavailable. Voice errors carry `{"detail": {"code", "message"}}`.

`route` is `rules` (phase 1), `claude` (phase 2) or `rules_fallback` (Claude failed, the rules answered).

Phase 4 adds no field: the memory is behind the same two routes. See [`docs/MEMORY.md`](docs/MEMORY.md).
Phase 6 adds `card` and the two `/v1/actions` routes. See [`docs/ACTIONS.md`](docs/ACTIONS.md).
Phase 7 adds no route to this service: the MCP server is its own process, `hr-mcp`, from the same jar (see below and
[`docs/MCP.md`](docs/MCP.md)).

## Tests

```powershell
./mvnw verify      # no Docker, no PostgreSQL, no Claude: Horilla, the speech service and Claude are played by fakes
./mvnw verify -Ppgvector   # needs Docker: a throwaway pgvector PostgreSQL and the real search models (first run downloads about 150 MB); includes the retrieval evaluation, the chat memory and the actions (restart, audit trigger, one live card) on PostgreSQL
```

The fixed conversations of Phase 4 run against a running assistant (and the real Claude) with `eval/ConversationRun`;
the command is in [`docs/MEMORY.md`](docs/MEMORY.md).

## Layout

```text
src/main/java/org/studyeasy/hrassistant/
  config/      settings record, the two RestClients, interceptor registration
  auth/        shared-secret and token check, the verified CurrentUser
  web/         controllers, error handler, request id and body limit filters
  dto/         request and response records
  horilla/     HorillaClient (the user's token, error mapping) and HorillaData (the read-only calls)
  assistant/   intent rules, reply templates, question guards, the route decision
  claude/      Spring AI and the Anthropic SDK live here: ClaudeAssistant, the @Tool methods, ClaudeNotes (the background call for the chat notes)
  history/     conversation and message tables, store, Cleanup (quiet chats every minute, 30-day deletion every hour)
  memory/      the chat memory (Phase 4): the chat_memory row and its store, what Claude is told and the budget, the notes rules;
               it uses only Spring AI's Message types and ChatMemory interface
  speech/      audio checks and the client of the speech container
  actions/     actions with approvals (Phase 6): the rules, the ledger and audit (JDBC), the LangGraph4j graph, the doors
               (service, controller) and the leave calls; Claude's two proposal tools are in claude/
  policy/      policy documents: reading files, chunks, the two ONNX models, the SQL store, hybrid search, the worker
src/main/java/org/studyeasy/hrmcp/  the Horilla MCP server (Phase 7), a second main class in the same jar: the three tools over HrTools,
               the OAuth sign-in (OAuthServer, Bridge), the door of /mcp (McpGate), the store and the audit; see docs/MCP.md
src/main/resources/  application.yml, application-mcp.yml (the MCP server's port and limits), prompts/system_v4.md and notes_v1.md (v2, v3 kept), db/migration/common/V1, V3 (chat_memory), V4 (actions) and V6 (the MCP sign-in and audit), db/migration/postgresql/V2 (pgvector) and V5 (action guards)
src/test/resources/conversation_eval/  the fixed conversations of Phase 4
speech/        the Python container that only transcribes
db/bootstrap.sql   one-time role and database creation
```
