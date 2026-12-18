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
| `DELETE /v1/conversations/current` | deletes the caller's own history |
| `GET/POST /v1/policies`, `GET /v1/policies/{id}`, `POST .../publish`, `.../reindex`, `.../withdraw`, `DELETE /v1/policies/{id}` | policy documents (Phase 3): each asks Horilla for the caller's `employee.add_policy` / `change_policy` / `delete_policy` first |

`/v1/chat` and `/v1/voice` also return `sources` (document, version, section, title) for policy answers. See [`docs/RAG.md`](docs/RAG.md).

Errors are `{"detail": ...}`: 401 not allowed or not signed in, 413 too large, 415 wrong format, 422 bad body, 503
Horilla or voice unavailable. Voice errors carry `{"detail": {"code", "message"}}`.

`route` is `rules` (phase 1), `claude` (phase 2) or `rules_fallback` (Claude failed, the rules answered).

## Tests

```powershell
./mvnw verify      # no Docker, no PostgreSQL, no Claude: Horilla, the speech service and Claude are played by fakes
./mvnw verify -Ppgvector   # needs Docker: a throwaway pgvector PostgreSQL and the real search models (first run downloads about 150 MB); includes the retrieval evaluation
```

## Layout

```text
src/main/java/org/studyeasy/hrassistant/
  config/      settings record, the two RestClients, interceptor registration
  auth/        shared-secret and token check, the verified CurrentUser
  web/         controllers, error handler, request id and body limit filters
  dto/         request and response records
  horilla/     HorillaClient (the user's token, error mapping) and HorillaData (the read-only calls)
  assistant/   intent rules, reply templates, question guards, the route decision
  claude/      the only package that uses Spring AI: ClaudeAssistant and the five @Tool methods
  history/     conversation and message tables, store, 30-day retention
  speech/      audio checks and the client of the speech container
  policy/      policy documents: reading files, chunks, the two ONNX models, the SQL store, hybrid search, the worker
src/main/resources/  application.yml, prompts/system_v3.md, db/migration/common/V1, db/migration/postgresql/V2 (pgvector)
speech/        the Python container that only transcribes
db/bootstrap.sql   one-time role and database creation
```
