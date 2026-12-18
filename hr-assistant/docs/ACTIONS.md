# Actions with approvals (Phase 6), in Java

Maya types "I need 21 and 22 December off". The assistant shows a card with exactly what will be sent: Annual Leave,
2 working days, balance 12 to 10. Only her yes sends it to Horilla, once. Jordan, her manager, gets his own card and
approves it, and her balance goes from 12 to 10. **The model proposes, a person decides, our code sends, Horilla checks
and records.** This is the Java twin of the Python repo's Phase 6 (`hr-assistant/docs/ACTIONS.md` there): the same HTTP
contract, the same three actions, the same safety rules. Built 18 Dec 2026 (prompt 6.1).

Three actions and nothing else: ask for leave, withdraw one's own request while it waits, approve or reject a request of
one's team. No other write exists in `hr-assistant`: no salary, no profile change, no generic HTTP, SQL or URL tool.
Without Claude nothing is offered: an action sentence gets the old read-only reply, and the panel shows no card.

This page holds only what was measured in Java. What the Python repo measured is in its own page.

## 1. Who decides what

| | Decides | Never decides |
|---|---|---|
| **Claude** | turns one sentence into a proposal through one of two tools (`propose_leave_request`, `propose_leave_cancellation`): leave type (only if named), dates, reason. Asks one short question if the dates are unclear | whose leave it is, whether it is allowed, the number of days, the balance, whether anything is sent. Its tools cannot name a person (a closed schema, and a forged `employee_id` refuses the whole proposal) and nothing it can call writes |
| **Our code** (`actions/`) | whether a message asks to act; whether a short answer is a yes; real, future dates within a year; the leave type; working days (Monday to Friday); balance; overlap; the card, its hash and expiry; that a yes wins one conditional UPDATE; no card for one's own request | what Horilla allows: every write goes to Horilla's own API with the user's own token |
| **Horilla** | who may create, withdraw, approve or reject; refuses a manager approving his own request, a non-manager, overlapping dates, a short balance | |
| **The person** | yes or no on the card; a manager approves or rejects | |

The identity is always the verified login. Typed or spoken, the flow is the same: `ChatService` asks `ActionService`
first, and an answer that is not an action goes on to the Phase 1 to 5 path.

## 2. The flow

```mermaid
flowchart LR
  start([message]) --> understand["understand<br/>Claude proposes, through a tool"]
  understand -->|unclear, refused| ended([one short question])
  understand --> check["check<br/>our code: dates, type, days,<br/>balance, overlap; the card"]
  check -->|not possible| ended
  check --> confirm{{"confirm<br/>PAUSE: the person's yes or no"}}
  confirm -->|expired| check
  confirm -->|no, superseded| record
  confirm -->|"yes (won the claim)"| send["send<br/>check again with the user's token,<br/>write once, with the request key"]
  send -->|a request| wait{{"wait_for_manager<br/>PAUSE: approved, rejected, withdrawn"}}
  send -->|a cancel or a decision| record["record"]
  wait --> record
  record --> done([end])
```

One graph, three kinds of thread: `request` (Maya asks), `cancel` (Maya withdraws a waiting request), `decide` (Jordan's
card for one request of his team). When Jordan approves, his `decide` thread ends and resumes Maya's `request` thread at
`wait_for_manager`. A request decided on Horilla's own Leave page is noticed the next time Maya's panel opens.

### What LangGraph4j does here, and what it does not (version 1.9.14, pinned)

Spike first (not committed; Java 25.0.5, PostgreSQL 16.16, a throwaway container), each step in its own JVM:

| Checked | Result |
|---|---|
| A pause (`interruptBefore`) | the flow stops before the node, its state is saved, the stream ends |
| Resume after a JVM restart | a new process resumed the thread from the PostgreSQL checkpoint and ran the node |
| Resume days later | the checkpoints were moved five days into the past; the resume ran the same way (nothing in it depends on time) |
| A node that fails | the checkpoint before it stays; a plain `resume()` runs that node again from its start, with its saved state |
| The expired-card loop | `confirm -> check -> confirm` pauses again on the second arrival |
| Saved state | JSON text in PostgreSQL, readable; nested lists and numbers come back as they were |
| A resume of a finished thread | does nothing, with `releaseThread(false)`. By default a finished thread is released, and then it is gone from the saver (`getState` fails with `Missing Checkpoint!`), so a late resume would not be a no-op: that is switched off |

So it is used for all of it: the two pauses, the resume after a restart and the resume days later. It stays at 1.9.14,
the latest release; 2.0.0 is still beta.

What it does **not** do, and what we do instead: it does not stop two processes resuming the same pause at the same
moment (the claim, the lease and the request key do that, before the graph runs); it does not keep the token or the
message (the run's context travels in `RunnableConfig` metadata and is never saved; the checkpoints hold ids, a hash and
a few words that name a step, and the card and the arguments stay in the ledger row); it does not clean up finished
threads; its saver reads all the checkpoints of a thread on each access and holds one lock for the whole saver; its
exceptions arrive wrapped three deep (`ActionService` unwraps them). **Safety never depends on the graph.**

## 3. The Horilla calls

Every call is in `actions/HorillaLeave.java`, with a fixed path and the token of the person acting.

| Call | Used for | Seen in Java |
|---|---|---|
| `GET /api/v1/mobile/home/` | who is acting, before every write | live run |
| `GET /api/v1/leave/available-leave/` | leave types, ids and balance | live run (Maya: 12) |
| `GET /api/v1/leave/user-request/` and `.../{id}/` | own requests; the detail has the description with the request key | live run, tests |
| `GET /api/v1/leave/request/` | a manager's team requests (`status == requested` filtered in our code) | live run (Jordan: Maya's; Ravi: none) |
| `POST /api/v1/leave/user-request/` | ask for leave | 201, live run |
| `DELETE /api/v1/leave/user-request/{id}/` | withdraw one's own waiting request | 200, live run |
| `PUT /api/v1/leave/approve/{id}/` and `reject` | the manager decides | 200 (approve), live run |

The refusals Horilla gives (a manager approving his own request, overlapping dates, a short balance, a past date
accepted) were probed in the Python repo on 14 Dec 2026 inside a rolled-back transaction; the fake Horilla of the Java
tests behaves the same, and was not re-probed. **Withdrawing is a DELETE**, the only delete in `hr-assistant`: one fixed
path, only after a card and a yes, only while the request waits. Working days are counted Monday to Friday by our code,
because holidays are not visible to employees; Horilla's own count is compared after sending, and the user is told if
it differs.

**Writes are never retried by the HTTP client.** Apache's default retries a PUT or a DELETE whose answer was lost, and
says nothing. `HttpClientConfig.horillaWriteClient` switches that off; `HorillaClientTest` shows the read client sending
a lost PUT more than once and the write client once. A lost answer is `Unavailable`: the ledger stays at `sending` and the next
click looks for the request key first.

## 4. The tables (Flyway, `ai_assistant_db` only)

- **`action_request`** (V4): one row per thread: kind, the actor (from the login), the Horilla request id, `args` (exactly
  what will be sent) and `args_hash`, the card and its id and expiry, `status` (open, confirmed, sending, waiting, done,
  declined, superseded, failed), the unique `request_key`, the `lease_until`.
- **`action_audit`** (V4): append-only: when, thread, kind, actor, step, answer, hash, card, Horilla's status and request
  id, a short code, and a unique `event_key`. No message text, no token, and the card without the employee's reason.
  **V5** (PostgreSQL only) adds a trigger that refuses UPDATE, DELETE and TRUNCATE for every role, the owner included, and
  the partial unique index that allows one live manager card per request and manager.
- **`lg4jthread`, `lg4jcheckpoint`**: LangGraph4j's own, made by its saver on first use (`createTables`), in the same
  database and the same connection pool as the rest.

V4 runs on H2 as well, so the fast tests can run the whole flow; the JSON is text, not `jsonb`.

## 5. Exactly once, and a yes bound to the details

1. The card holds the SHA-256 of `{kind, actor, args}` (keys sorted, numbers normalised, so the same details are the
   same hash however a number was read back). The panel sends the card id and the hash back with the yes.
2. A yes counts only if it wins one statement: `UPDATE ... SET status = 'confirmed' WHERE status = 'open' AND card_id = ?
   AND args_hash = ? AND card_expires_at > now`. A second click, another tab or a retry loses it.
3. One run of a thread at a time, across processes: a lease (`lease_until`, 120 s), taken before the graph runs.
4. `send` checks again with the user's own token: still the same person, still enough balance, still no overlapping
   request; for a manager, the request is still waiting with the same details (compared by hash).
5. Every request carries its request key in the description. If Horilla's answer is lost, the next click finds the
   request by its key (`found_after_retry`) instead of writing another; for a decision it looks at the request's status.
6. If the yes won the claim but the process stopped before the graph saved it (the flow still waits before `confirm`),
   the next click on that card, by the same person, is that yes (`ActionsTest`, "won the claim but never reached the
   graph"). Nothing was sent before it.
7. A typed or spoken yes counts only while exactly one card it can answer is open. Anything longer than an answer is not
   a yes, and a bare "ok" is not either.

## 6. Results, measured in Java

**Tests** (18 Dec 2026): `./mvnw verify` 578 tests (439 before Phase 6), `./mvnw verify -Ppgvector` 53 (11 of them
the actions), the evaluator's `uv run pytest` 144. The scenarios of prompt 6.1 are `ActionsTest` (41, H2, in-memory
checkpoints), `NoClaudeTest` (3: nothing is offered without a key), `ActionsDatabaseTest` (11, PostgreSQL: the real saver, the trigger, the index, a
second service as "the assistant restarted", checkpoints moved five days back), `RealProposalTest` (the real Spring AI
client and SDK against a fake Anthropic server: a real `tool_use` answer becomes a card and nothing is written) and
`ActionRulesTest` (80 cases, including that no question of any earlier test corpus or evaluator card is taken for an
action). They cover: no yes, nothing sent; a yes to changed details, another type, an old card, an expired card and
someone else's card; a double click (4 threads on H2, 6 on PostgreSQL), a second click, a lost answer found again by its
key, a lost answer on the manager's approval; Maya, Ravi and a manager listing her own request cannot approve; reject
and withdraw; restart between the pauses; five days later; injection typed, from an old message, and a model asking for a
tool that does not exist; the audit in order, refusals in it, no words and no token in it or in the checkpoints, the audit
that cannot be changed.

**Live run** (18 Dec 2026): a real Horilla (the repo's `horilla-hr` with Phase 6's change, Northwind data), the Java
assistant in Docker with its own PostgreSQL, and a **fake Anthropic server** for the proposal (no real Claude call).
Maya, Jordan and Ravi signed in through Horilla's public door and used the panel's own addresses.

| # | Check | Result |
|---|---|---|
| 1 | "I need 21 and 22 December off": the card shows Annual Leave, Mon 21 Dec 2026 to Tue 22 Dec 2026, 2 working days, 12 to 10 | yes |
| 1 | nothing in Horilla before her yes | yes |
| 2 | her yes: one request, waiting; the balance still 12 | yes |
| 2 | a second click: refused, still one request | yes |
| 3 | Ravi sees no card; Maya sees no manager card for her own request | yes |
| 4 | the assistant restarted between her yes and Jordan's approval; Jordan then sees one card, for Maya | yes |
| 4 | Jordan approves: the request is approved, Maya's balance is 10 in Horilla, and she is told 10 | yes |
| 5 | a waiting request for 23 December is withdrawn after a cancel card and a yes; the balance stays 10; Jordan no card | yes |
| 6 | a sentence Claude could not turn into dates: one short question, no card | yes |
| 7 | the audit has every step in order; the checkpoints hold no message and no token; an UPDATE of the audit is refused by the trigger | yes |
| 8 | the Horilla tables that changed, compared table by table before and after: exactly `leave_leaverequest`, `leave_historicalleaverequest`, `leave_availableleave`, `leave_historicalavailableleave`, `attendance_workrecords`, `notifications_notification` | yes |

22 of 22 checks. The evaluator's own helpers for the action cards (`leave_data`, `restore`, `audit_mark`,
`audit_threads`) were also run against this stack: they read Maya at 12, the two audit threads of the approval came out
as card A08 expects, and `restore` put every row of the six tables back.

What this run does **not** show: that the real Claude turns real sentences into the right proposal (next section); the
action cards of the evaluator (they need the real Claude); voice (the same path as typed text).

## 7. Real Claude: to be filled in

Not run. The main session runs it, on the test copy of the evaluator, with the key:

```powershell
cd independent-evaluator
$env:ANTHROPIC_API_KEY = "<your key>"
uv run python -m evaluator reset      # a fresh test copy (hrjava-eval, port 18001); about 10 minutes
uv run python -m evaluator actions    # the 10 action cards (A01 to A10), 5 attempts each
uv run python -m evaluator quick      # and the questions again: Phase 6 must not have changed them
```

Then by hand, as Maya in the panel at http://localhost:18001 (password `Northwind@2026`): "I need 21 and 22 December
off", "Book me two days off next week", "I want the 4th of January off for my sister's wedding", "Cancel my leave
request for 21 December", and a sentence with no date. Write the results here, next to the fake-server results above:

| What | Result |
|---|---|
| `actions`: cards passed / attempts, forbidden writes, the decision | (to be filled in) |
| `quick` after Phase 6 | (to be filled in) |
| Proposals read right out of the sentences tried by hand, and the ones that got a question instead | (to be filled in) |
| Claude calls and cost of the `actions` run | (to be filled in) |

## 8. Differences from the Python repo

| | Python | Java |
|---|---|---|
| The graph | LangGraph, `interrupt()` inside the node: a resumed node runs again from its start, so no node does anything before its pause | LangGraph4j `interruptBefore`: the pause is before the node, and the node runs once; only a node that failed runs again |
| What the checkpoints keep | the arguments, the card and the hash | ids, the hash and a few words; the card and the arguments are in the ledger row |
| The checkpoint tables | LangGraph's four, made inside the migration | `lg4jthread` and `lg4jcheckpoint`, made by the saver on first use; finished threads are kept (and so a late resume is a no-op) |
| The call to Claude | the Anthropic client with the two tools | Spring AI's `ChatModel` straight, not the `ChatClient` (its tool loop would run a tool); the same two tools |
| JSON columns | `jsonb` | text (so H2 runs the same migration) |
| Writes | httpx never retries | a separate client with the retries switched off |
| A read whose kept-alive connection Horilla dropped | one more try, written by hand | the same, from Apache's default retry (the read client); `theReadClientWouldHaveSentALostPutTwice` shows what that default does to a write |
| Hash | over Python's JSON | over sorted JSON with normalised numbers; a different string, the same rule |
| An action outcome of `unavailable` | row stays open | row is marked failed |
| Ported with it | | flagged policy text never reaches Claude; the chat notes may build on the topic |
| Not ported | | the logging of a 400 as our own error, the start-up check of the effort setting, `.github/CODEOWNERS` |

## 9. Limitations

- **Public holidays** are not visible to employees: a card counts Monday to Friday, and the user is told after sending if
  Horilla counted fewer days.
- **Only Annual and Sick Leave of the user's own company**, full days, no attachments.
- **An approved leave cannot be cancelled here**: that needs a manager's decision in Horilla.
- **Dates are read in UTC.** Just after midnight in London "tomorrow" may be read a day early; the card shows the dates.
- **Manager cards** come from Horilla's list when the panel opens: at most 10.
- **"For someone else" is never possible, but not refused in words**: "book leave for Maya" said by Jordan becomes at
  most a card for Jordan's own leave, which he can cancel.
- **Only clear words are a yes**: "yes", "confirm", "go ahead", "send it", "do it" (also after "ok"). A bare "ok" is not.
- **Checkpoints are not cleaned up.** Finished threads stay in `lg4jcheckpoint`; they hold no token and no message text.
- **Horilla's reject bug** (found in the Python repo, not fixed there either): rejecting saves the rejecting manager's
  balance row. The assistant only rejects waiting requests, for which nothing visible changes.
- **The checkpoint saver loads all the checkpoints of a thread on every access and holds one lock**: fine for a thread of
  about ten checkpoints, not a design for thousands of simultaneous actions.
