# AI Engineering on a HR System - the Java version

StudyEasy course project: an AI assistant for **Horilla HR**, built in **Java** (Spring Boot 4.2 + Spring AI 2.1).
It is the Java twin of [ai-engineering-hr-system](https://github.com/chaandsheikh/ai-engineering-hr-system),
where the same assistant is built in Python (FastAPI).

| Looking for | Go to |
|---|---|
| The Northwind seed script | [`horilla-hr/northwind_seed.py`](horilla-hr/northwind_seed.py), see step 2 below |
| The account list | [`docs/northwind-accounts.md`](docs/northwind-accounts.md) |
| The prompts for every step | [`docs/hr-assistant/prompts.md`](docs/hr-assistant/prompts.md), phases 1 to 7 so far |
| The independent evaluator and the release gate | [`independent-evaluator/README.md`](independent-evaluator/README.md) |

## What is here

```
ai-engineering-hr-system-java/
├── horilla-hr/      Horilla 2.4.0 (Django), with northwind_seed.py
├── hr-assistant/    the Java assistant (from phase 1)
├── independent-evaluator/   the exam for the assistant: a separate Python program (phase 5)
└── docs/            account list, architecture page and the phase prompts
```

## 1. Run Horilla

Needs Docker Desktop.

```powershell
cd horilla-hr
docker compose up -d --build
```

Open http://localhost:8000, click **Initialize Database**, enter the init password from
`docker-compose.yml` (`DB_INIT_PASSWORD`), and create your admin and company.

Already running Horilla from the Python repo? Use that one, or stop it first: both use port 8000 and the same
Docker project name.

## 2. Load the Northwind sample data

```powershell
docker compose exec -T web sh -c "python manage.py shell < northwind_seed.py"
```

It creates 9 made-up people in two companies, leave policies, weekends and holidays. Safe to run again.
Every login uses the local test password `Northwind@2026`, for example `maya@northwind.example`
(12 of 18 Annual Leave days left). The [account list](docs/northwind-accounts.md) has everyone.

## 3. Run the assistant

Needs Horilla from step 1 running with the Northwind data from step 2. The assistant is its own Compose
project with its own PostgreSQL (more in [`hr-assistant/README.md`](hr-assistant/README.md)).

```powershell
cd hr-assistant
copy .env.example .env      # then edit .env: set the three passwords or secrets, and your key if you have one
docker compose up -d --build
```

Put the same `ASSISTANT_SHARED_SECRET` into `horilla-hr/.env` and restart Horilla (`docker compose up -d` in
`horilla-hr`). Then sign in at http://localhost:8000 as `maya@northwind.example` / `Northwind@2026`, click **AI** and
ask "How many annual leave days do I have left?" (answer: 12). Asking for Jordan's salary is refused.

- Without `ANTHROPIC_API_KEY` the rules from phase 1 answer every question. With a key, Claude takes the questions
  the rules do not handle, through Spring AI, with five read-only tools and the policy search. It also remembers the
  chat (phase 4): "What about the second one?" works, a quiet chat is forgotten after 30 minutes, at logout and by
  **Clear chat**.
- With a key, it can also act (phase 6), on three things only: type "I need 21 and 22 December off" and a card shows
  exactly what will be sent (Annual Leave, 2 working days, 12 to 10); only your yes sends it, once. Your manager gets
  his own card and approves or rejects. Details and the safety rules: [`hr-assistant/docs/ACTIONS.md`](hr-assistant/docs/ACTIONS.md).
- With `COMPOSE_PROFILES=mcp` in `.env`, a second container, `hr-mcp` (port 8200), serves three read-only tools to Claude Code or
  another MCP client. The person signs in at Horilla and clicks **Authorise access**; the client reads their own leave and
  nothing else. Details: [`hr-assistant/docs/MCP.md`](hr-assistant/docs/MCP.md).
- The microphone button sends your voice to a small Python container (`hr-assistant/speech`) that only turns audio
  into text. It has no internet, and audio is never stored.
- Already running the Python assistant from the other repo? Stop it first: it uses the same port 8100 and the same
  name `hr-assistant` on Horilla's network. The Java one is its own Compose project, `hr-assistant-java`, so the
  two never share containers or data.
- The assistant joins Horilla's Docker network, `horilla-hr_default` by default. If your Horilla runs under another
  Compose project name, set `HORILLA_NETWORK` in `hr-assistant/.env`.

## 4. The phases

Each phase is built on its own branch and then merged, so `main` always holds every finished phase.
The phases follow the [platform roadmap](https://hr-retail-ai-platform.studyeasy.org/), up to P07.

| Phase | Branch | What it adds | Status |
|---|---|---|---|
| P00 | `setup-horilla-and-northwind` | Horilla, the Northwind people and the account list | ready |
| P01, P02 | `phase-01_02-voice-and-claude-tools` | voice and text assistant, then Claude tool calling | ready |
| P03 | `phase-03-rag` | HR policy documents, hybrid search and citations ([`docs/RAG.md`](hr-assistant/docs/RAG.md)) | ready |
| P04 | `phase-04-conversation-memory` | memory and context engineering ([`docs/MEMORY.md`](hr-assistant/docs/MEMORY.md)) | ready |
| P05 | `phase-05-independent-evaluation` | the evaluator and the release gate ([`independent-evaluator`](independent-evaluator/README.md)) | ready |
| P06 | `phase-06-agentic-approvals` | leave requests with a confirm card and the manager's approval ([`docs/ACTIONS.md`](hr-assistant/docs/ACTIONS.md)) | ready |
| P07 | `phase-07-mcp` | the assistant's read tools as an MCP server with OAuth sign-in through Horilla ([`docs/MCP.md`](hr-assistant/docs/MCP.md), [ADR-010](hr-assistant/docs/ADR-010-mcp-sign-in.md)); the Python repo's Agent SDK comparison is not ported, there is no Java version of that SDK | built |

## The shape

```
Horilla page (AI button + chat panel)
  -> Django bridge inside Horilla (/ai-assistant/ask/, same login)
    -> hr-assistant (Java, Spring Boot 4, port 8100)
      <-> Claude (Spring AI)        <-> Horilla REST API, as the signed-in user
```

- Horilla stays Python/Django. Only the assistant is Java.
- The assistant keeps the same HTTP contract as the Python one, so Horilla's AI button works with either.
- Horilla's own permissions decide what each user can see. The model never decides permissions.

## About the Horilla copy

`horilla-hr/` is a copy of [horilla/horilla-hr](https://github.com/horilla/horilla-hr) at release 2.4.0
(commit `6c15617b8`), under its own licence (LGPL-2.1, see `horilla-hr/LICENSE`), plus `northwind_seed.py`.
All people in the sample data are made up; the passwords are for local testing only.
