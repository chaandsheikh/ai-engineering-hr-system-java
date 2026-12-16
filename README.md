# AI Engineering on a HR System - the Java version

StudyEasy course project: an AI assistant for **Horilla HR**, built in **Java** (Spring Boot 4 + Spring AI).
It is the Java twin of [ai-engineering-hr-system](https://github.com/chaandsheikh/ai-engineering-hr-system),
where the same assistant is built in Python (FastAPI).

## The shape

```
Horilla page (AI button + chat panel)
  -> Django bridge inside Horilla (/ai-assistant/ask/, same login)
    -> hr-assistant (this repo, Spring Boot 4, port 8100)
      <-> Claude (Spring AI)        <-> Horilla REST API, as the signed-in user
```

- **Horilla stays Python/Django** and runs from the Python repo in Docker. Nothing in Horilla changes.
- This assistant keeps the **same HTTP contract** as the Python one (`/v1/chat`, `/v1/actions`, `/v1/policies`,
  headers `X-Assistant-Secret` and `X-Horilla-Token`), so Horilla's AI button works with either.
- Horilla's own permissions decide what each user can see. The model never decides permissions.

## Stack

| Topic | Java choice |
|---|---|
| Web, config, security | Spring Boot 4, Spring Web MVC, Spring Security filter for the shared secret |
| Calls to Horilla | `RestClient` with the user's short-lived token |
| Own database | PostgreSQL + pgvector, Spring Data JPA, Flyway |
| Claude and tools | Spring AI `ChatClient` + `@Tool` |
| RAG over HR policies | Spring AI document readers, splitter and `PgVectorStore` |
| Chat memory | Spring AI `ChatMemory` + a small notes table |
| Actions with approvals | LangGraph4j (pause for the employee's yes and the manager's approval) |
| MCP server | Spring AI MCP server |
| Evaluation | the Python `independent-evaluator` from the Python repo, pointed at this service |

## Phases (one branch each, like the Python repo)

| Branch | What it adds |
|---|---|
| `phase-01_02-assistant-and-claude-tools` | Spring Boot skeleton, same contract, Docker beside Horilla, Claude tool calling |
| `phase-03-rag` | HR policy documents, search and citations |
| `phase-04-conversation-memory` | memory and context engineering |
| `phase-05-independent-evaluation` | the evaluator and the release gate |
| `phase-06-agentic-approvals` | leave requests with a confirm card and the manager's approval |
| `phase-07-mcp` | the assistant's tools as an MCP server |

Status: the repository is set up; phase 1 is next.
