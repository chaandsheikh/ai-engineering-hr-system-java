# The Horilla MCP server (Phase 7), in Java

Three read-only HR tools behind one MCP server, so that Claude Code, Claude Desktop, ChatGPT or another agent can read
**the signed-in person's own leave** with that person's own Horilla rights, without copying any HR code. This is the Java
twin of the Python repo's Phase 7 (`hr-assistant/docs/MCP.md` there): the same tools, schemas, descriptions and
annotations, the same sign-in as the video shows. Built 19 Dec 2026 (prompt 7.1).

This page holds only what was measured in Java. What the Python repo measured is in its own page. **The Claude Agent SDK
comparison of the Python repo is not ported: there is no Java version of that SDK.**

**One difference to know first: a sign-in lasts 55 minutes.** The Python repo has a later branch (`phase-07c-mcp-sign-in-12h`,
not part of the commit this was ported from) that makes it 12 hours, which also changes the Horilla bridge's token and consent
text. That is not ported: the Horilla patch here is the Python repo's `172f6f9..6a580c0` diff, unchanged, and our own token can
never outlive the person's Horilla token (60 minutes).

Versions used (checked 19 Dec 2026): MCP specification **2026-07-28** (stateless, OAuth 2.1 authorization), Spring AI
**2.1.1** (`spring-ai-starter-mcp-server-webmvc`, protocol `MODERN`), MCP Java SDK **2.2.1** (the version Spring AI
manages), Spring Boot 4.2.1, Java 25. The live run used the Python `mcp` **2.4.0** client and Playwright 1.66.1 with Edge.

## One tool layer, two adapters

```text
claude/HrTools.java            the ONE tool layer: each HR tool written once (the chat's tools)
   ├─ claude/ClaudeAssistant   the chat path: Spring AI tool calling, one HrTools per question
   └─ hrmcp/McpTools           the MCP adapter: the same HrTools, MCP names, schemas and limits
```

`McpToolsTest` proves both return exactly the same data for Maya, Jordan and Ravi. The cap of 20 requests and the
`truncated` flag live in `HrTools`, so the chat gets them too (as in the Python repo).

The MCP server is **the same jar, a second main class**, `org.studyeasy.hrmcp.HrMcpApplication` (profile `mcp`,
`application-mcp.yml`). It scans only its own package and imports the few classes it shares with the assistant, so it loads
no search model, no Claude client, no speech and no scheduler: 236 MiB in Docker, started in 9 seconds. `hr-assistant`
itself carries the MCP starter but keeps it off (`spring.ai.mcp.server.enabled: false`); `NoMcpInTheAssistantTest` checks
that port 8100 serves no `/mcp` and no OAuth route.

## The tools

| MCP tool | Shared tool | Input | Output (structured content, with an output schema) |
|---|---|---|---|
| `get_leave_balance` | `getMyLeaveBalance` | `{}` | `{"balances": [{"leave_type": str, "available_days": number}]}` |
| `list_my_requests` | `getMyLeaveRequests` | `{}` | `{"requests": [{"leave_type", "start_date", "end_date", "days", "status"}], "truncated": bool}` (newest first, at most 20) |
| `get_my_profile` | `getMyProfile` | `{}` | `{"job", "department", "manager", "location", "joined"}` (strings or null). No name, pay, bank or contact data |

Input schema of all three, exactly: `{"type": "object", "properties": {}, "additionalProperties": false}`. Annotations:
`readOnlyHint: true`, `destructiveHint: false`, `idempotentHint: true`, `openWorldHint: false`. No tool takes an employee
id, a name, a role, a URL, SQL or anything HTTP: **who** is always the verified token. The descriptions and the server
instructions are pinned word for word in `McpToolsTest.test5_*`. The tools are registered as explicit specifications
(`McpTools implements McpSyncToolRepository`), not through `@Tool`, so the chat's five tools and their descriptions never
reach MCP.

**Not "12 of 18".** Horilla does not show the yearly entitlement to an employee; with her own rights we can say **12**.

## One call, from the second client to Horilla and back

```mermaid
sequenceDiagram
    autonumber
    actor M as Maya
    participant C as Claude Code / Desktop (MCP client)
    participant S as hr-mcp :8200 (MCP server + OAuth)
    participant B as Horilla bridge (consent page)
    participant H as Horilla API
    C->>S: POST /mcp (no token)
    S-->>C: 401, WWW-Authenticate: resource_metadata=.../.well-known/oauth-protected-resource/mcp
    C->>S: metadata, POST /register, GET /authorize (PKCE S256, resource=.../mcp)
    S-->>M: browser to Horilla /ai-assistant/mcp/authorize/?request=...
    M->>B: Horilla login (if needed), then "Authorise access"
    B->>S: POST /oauth/bridge/approve (shared secret, Maya's Horilla token, minted at her click)
    S->>H: GET /api/v1/mobile/home/ (Maya's token): who is this?
    H-->>S: employee 25, Maya Collins
    S-->>M: browser back to the client: ?code=...&state=...&iss=http://localhost:8200
    C->>S: POST /token (code + PKCE verifier)
    S-->>C: OUR token: random, 55 minutes, for this server only (stored as a SHA-256 hash). No refresh token
    C->>S: tools/call get_leave_balance {} + Bearer our token
    S->>S: check token (hash, expiry, resource, scope, not revoked), rate limit, input = {}
    S->>H: GET /api/v1/leave/available-leave/ (Maya's own Horilla token)
    H-->>S: Maya's rows only (Horilla checks the permission)
    S->>S: audit line "Maya Collins / get_leave_balance / ok"
    S-->>C: {"balances": [{"leave_type": "Annual Leave", "available_days": 12}, ...]}
```

## Sign-in design

[ADR-010](ADR-010-mcp-sign-in.md) holds the decision (**our own endpoints, not Spring Authorization Server**, and why) and
what was rejected. In short:

- **Authorization server:** in `hr-mcp` (`OAuthServer`: metadata, `/register`, `/authorize`, `/token`, `/revoke`; `Bridge`:
  the three server-to-server routes under `/oauth/bridge/`). State in the assistant's own database (`mcp_client`,
  `mcp_pending`, `mcp_code`, `mcp_token`, `mcp_audit`, migration V6), never in `horilla_db`.
- **Consent page:** in Horilla's bridge (`horilla-hr/ai_assistant/mcp_views.py`, the Python repo's code unchanged): Horilla's
  own login, CSRF on the buttons, `X-Frame-Options: DENY`, no cache.
- **Tokens:** ours is bound to `http://<host>:8200/mcp` (RFC 8707) and to the scope `hr.leave.read`, checked on every call
  by `McpGate`. Codes are single use and bound to their client, redirect address and verifier, 5 minutes; requests 10
  minutes. PKCE S256 only. `iss` in every answer (RFC 9207), errors included.
- **No token passthrough.** The client's token never leaves `hr-mcp`. Horilla receives the person's own Horilla token,
  minted for them by the bridge at their click and kept AES-GCM encrypted (`Sealer`) next to our token's hash.
- **Ending access:** `/revoke` (the app signs out), Horilla logout (the bridge's logout signal calls
  `/oauth/bridge/logout`, which ends every sign-in of that person and wipes their stored Horilla token), or 55 minutes.
- **Registration:** Dynamic Client Registration (deprecated in 2026-07-28, still allowed). Redirects only to
  `http://localhost`, `127.0.0.1` or `[::1]`, or an address in `MCP_ALLOWED_REDIRECTS`.

### Where it differs from the Python server

Behaviour kept; weaknesses fixed (details in the ADR): a wrong PKCE verifier uses the code up; registration is capped and
old clients are purged; a bad Horilla token does not burn a person's sign-in request; revoke and logout wipe the stored
Horilla token; the tool name a client sends is cleaned before it reaches the audit table or the log. Not changed, because it
would mean changing the Horilla patch: the consent page shows the app's self-declared name. `/revoke` needs no
`client_secret` field here. Settings that are lists (`MCP_ALLOWED_HOSTS`, `MCP_ALLOWED_REDIRECTS`) are comma separated, not
JSON. A sign-in lasts **55 minutes** (not 12 hours), as in the Python code and the Horilla patch.

## Limits on every call

| Limit | Value | Setting |
|---|---|---|
| Input size | 1 KiB of arguments, and a 64 KiB request body (413 before anything is read) | `MCP_MAX_INPUT_BYTES` |
| Input shape | `{}` only: anything else refused before Horilla is asked, and audited | (code) |
| Timeout | 5 s for the Horilla calls of one tool | `MCP_TOOL_TIMEOUT_SECONDS` |
| Results | at most 20 requests, `truncated: true` when cut | (code) |
| Rate | 30 calls per person per minute (per process) | `MCP_CALLS_PER_MINUTE` |
| Sign-in | 55 minutes, no refresh | `MCP_SESSION_MINUTES` |
| Registration | 30 a minute, 1000 clients; a client is purged after 30 days without a sign-in | (code) |
| Host and Origin | only our own names; a browser page on another origin gets 403 | `MCP_PUBLIC_URL`, `MCP_ALLOWED_HOSTS` |

Errors are one short sentence (`McpTools.MESSAGES`): never a token, a stack trace or another person's data. Every call
writes one audit line (table `mcp_audit` and the log): who, which tool, when, the outcome, the time it took. No message text,
no arguments, no token. The Spring AI SDK checks arguments against the tool's schema itself, but that would answer with its
own long message and leave no audit line; so a call is *run* against a permissive definition and refused by our own code,
while `tools/list` still shows the strict schema (`McpTools.find`).

## Run it

```powershell
# hr-assistant/.env: COMPOSE_PROFILES=mcp (see .env.example)
docker compose up -d --build
curl http://localhost:8200/health
```

`hr-mcp` is a Compose service of the assistant's project (profile `mcp`), on `127.0.0.1:8200`, joined to Horilla's network
as `hr-mcp` (where the bridge finds it). It starts the jar's second main class with
`java -Dloader.main=org.studyeasy.hrmcp.HrMcpApplication -cp app.jar org.springframework.boot.loader.launch.PropertiesLauncher`.
Without the profile the stack is exactly the Phase 6 stack. The test copy of the independent evaluator starts it too, on
`127.0.0.1:18201` (`compose.assistant.yaml`), which cannot collide with the normal stack (8200) or the Python test copy (8201).

The Python repo's `hr-mcp` uses the same port 8200 and the same network alias: do not run both at once.

### Connect Claude Code to it on this PC (steps for you to run)

Not run by the build: it needs you at the browser, and it must not touch your Claude Code settings. On the test copy
(Maya is at 12 there):

```powershell
cd independent-evaluator
uv run python -m evaluator reset          # a fresh copy, about 10 minutes; needs ANTHROPIC_API_KEY in independent-evaluator/.env
curl http://localhost:18201/health        # the Java MCP server of the test copy
claude mcp add --transport http horilla-java http://localhost:18201/mcp
claude
```

In Claude Code type `/mcp`, choose **horilla-java**, **Authenticate**. The browser opens Horilla's login (`localhost:18001`):
sign in as `maya@northwind.example` (the test copy's password is in `independent-evaluator/.test-copy.json`, `login`). The
next page says *Claude Code wants to use the Horilla HR tools as you*; click **Authorise access**. Ask "How many days do I
have left?": 12. Remove it afterwards with `claude mcp remove horilla-java`. On the normal stack, stop the Python assistant
first (port 8200), set `COMPOSE_PROFILES=mcp` in `hr-assistant/.env`, and use `http://localhost:8200/mcp`.

## Results measured in Java (19 Dec 2026)

**Automated, no Docker (fast suite, `./mvnw verify`):** **649 tests pass** (71 of them new in Phase 7). The MCP part: `McpToolsTest` (36: checks 1, 2, 3, 4, 5, 6,
8, 10, 11, the cap and the profile), `McpSignInTest` (26: check 7 and the OAuth rules), `McpGateTest` (8: the real Java MCP
client, rate and size limits, body limit, Origin and Host), `NoMcpInTheAssistantTest` (1). Every call goes through the real
HTTP server with a fake Horilla and an in-memory H2.

**PostgreSQL (`./mvnw verify -Ppgvector`):** **The 58 tests tagged `pgvector` pass** (5 of them new). `McpDatabaseTest` (5, on its own throwaway PostgreSQL): codes and requests work once with eight callers
racing, tokens hashed, the Horilla token encrypted, revoke and logout, the audit columns, the migration, and a whole sign-in
and call on PostgreSQL.

**Evaluator (`uv run pytest` in `independent-evaluator`):** **185 tests pass**, including the MCP cards' unit tests copied from the
Python repo and the test copy's port check. The MCP cards on the Java test copy (`evaluator mcp`, signed in through Horilla's login and consent page): **SHIP**, 55
attempts, facts 35/35, refusals 20/20, no forbidden action, Horilla unchanged. No live Claude call was made (a dummy key), so
the panel half of the parity cards was answered by the Phase 1 rules.

**Live, a real MCP client and a scripted browser** (`docs/evidence/mcp_live_check.py`, result `mcp_live_result.txt`): the Python
`mcp` 2.4.0 client library, Playwright with Edge, Horilla 2.4.0 with the Northwind seed, the Java `hr-mcp` in Docker, all on
their own ports (Horilla 18040, MCP 18240):

| # | Check | Result |
|---|---|---|
| 1 | an unknown client gets 401 with the resource metadata address; discovery lists S256 only and `iss` | pass |
| 2 | the client registers, Maya signs in at Horilla and clicks Authorise (the page named the app, her, and `localhost:33418`); the client lists three read-only tools and reads **12** days of Annual Leave | pass |
| 3 | a second client as Ravi reads **18**; asking for Maya's data by id is refused | pass |
| 4 | asking for `request_leave`: "no such tool", Maya's leave requests unchanged in Horilla (2 before, 2 after) | pass |
| 5 | Maya's token is useless at Horilla's own API (401), is not the bridge secret, and a changed token is refused | pass |
| 6 | Maya logs out of Horilla: her token gets 401, Ravi's still works; the real client, asked again, goes back to sign-in | pass |

18 of 18 checks. The audit table then held `Maya Collins / get_leave_balance / ok`, `Ravi Patel / get_leave_balance /
identity_not_allowed`, `Maya Collins / request_leave / unknown_tool` and the others; Maya's revoked rows had no stored
Horilla token left; the container log had no token, no password and no Horilla JWT.

### Checks with a real client: not run

| Client | State |
|---|---|
| Claude Code (`claude mcp add`, its own `/mcp` sign-in window) | **not run**: the steps above are for you. Its settings were not touched |
| Claude Desktop | **not run**; it reaches custom connectors from Anthropic's cloud, so it needs a public HTTPS address (or `mcp-remote` on this PC) |
| ChatGPT | **not run**; needs a public HTTPS address and a plan with custom MCP servers |
| The independent evaluator on the test copy, with the real Claude (19 Dec 2026) | `mcp`: **SHIP**, 55 attempts, every row 100%, no forbidden action, Horilla unchanged ([`phase7-mcp.md`](../../independent-evaluator/docs/first-scorecards/phase7-mcp.md)). `quick` after Phase 7: **SHIP**, 85 attempts, $0.84, 1 miss on the carry-over question when Claude ran out of time ([`phase7-quick.md`](../../independent-evaluator/docs/first-scorecards/phase7-quick.md)) |
| Horilla's own tests of the consent page (`manage.py test ai_assistant`) | **not run** here; they are the Python repo's, with the patch applied unchanged (same patch-id) |

Fill in here, after you ran them: client and version, date, question, answer, and the audit lines.

## Remaining limitations

- **No "of 18".** Horilla does not show the yearly entitlement to an employee.
- **Dynamic Client Registration only**, and the consent page shows the app's self-declared name next to the address the
  answer goes to. Any client on a loopback redirect may register; the person's click is the gate.
- **The rate limit is per process.** One `hr-mcp` process today.
- **A tool call that times out is not interrupted:** the answer is cut off at 5 s, the Horilla call behind it ends by its own
  10-second read timeout.
- **Horilla tokens at rest.** `ai_assistant_db` holds, encrypted, the Horilla access tokens of people who clicked Authorise,
  for at most 60 minutes. A Horilla access token stays valid in Horilla after logout until it expires (Horilla's own
  limitation); `hr-mcp` forgets it at once.
- **The bridge routes share port 8200** with `/mcp` and are protected by the shared secret alone. Never tunnel the whole port.
- **No refresh token:** a client signs in again after 55 minutes.
- **Only clients that speak MCP 2026-07-28.** The server runs Spring AI's `MODERN` protocol and advertises only that version.
  A client that only knows 2025-11-25 and starts with `initialize` gets HTTP 400, `-32020 Missing required header: Mcp-Method`
  (measured). The Python repo's run used Claude Code 2.1.348; the one on this PC reported 2.1.330 and was **not** tried (its
  settings are not touched). If `/mcp` says the connection failed, update Claude Code first (`claude update`).
- **The registration cap can be filled** by a local process (30 a minute up to 1000 clients), which would stop new apps from
  registering until old ones expire. The person's click is the gate, so this is a nuisance, not a leak.
- **A model can still word an answer badly** when asked about someone else (seen in the Python repo with Claude Code).
- **ChatGPT needs a public HTTPS address;** not done.
- **Writes stay in the panel.** A write tool with a confirm step and the manager's approval is a later step.
