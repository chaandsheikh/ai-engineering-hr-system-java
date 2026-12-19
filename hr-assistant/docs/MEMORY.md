# Conversation memory in Java (Phase 4)

Follow-ups such as "what about the second one?" are understood, what is sent to Claude stays small, and nobody's chat
or old figures leak. The Java twin of the Python assistant's Phase 4: same HTTP contract, same behaviour, same rules.
Every number in this file was measured by this Java code on this machine; none is copied from the Python report. The
checks with the real Claude have their own marked place (section 5).

> **Status: built, tested with fakes and run live against a real Horilla without Claude.**
> The results with the real Claude are still to be added in section 5.

## 1. One question, from login to saved notes

```mermaid
sequenceDiagram
    participant B as Panel (typed or spoken)
    participant H as Horilla bridge
    participant A as hr-assistant
    participant D as assistant-db
    participant C as Claude
    B->>H: question (session cookie)
    H->>A: question + 5-minute token
    A->>H: who is this? (token)
    H-->>A: employee 25
    A->>D: lock the chat_memory row of employee 25, forget it if quiet for 30 minutes
    D-->>A: state, summary, newest messages after starts_after
    Note over A: refusals look at the message alone
    A->>C: rules + tools + notes + question (at most 4,000 tokens, counted locally)
    C->>A: tool call
    A->>H: fresh figures (token) or policy search
    A-->>C: result
    C-->>A: answer
    Note over A: is every figure from a tool, or said by the employee?
    A->>D: save question and answer (the epoch it started in)
    A-->>B: answer
    A->>C: in the background: the employee's new words
    C-->>A: proposed notes
    A->>D: save what fits, if epoch and version still match
```

| Step | Code (`org.studyeasy.hrassistant`) |
|---|---|
| read the chat, background notes | `memory/MemoryService`, `memory/MemoryStore` (every query by employee id) |
| what Claude is told, the budget, what may be noted | `memory/ChatContext`, `memory/NotesRules`, `memory/Figures` (plain functions) |
| the holder of what may be sent | `memory/EmployeeChatMemory` (Spring AI's `ChatMemory`) |
| refusals, follow-up detection | `assistant/AssistantService`, `QuestionGuard`, `RulesAnswerer`, `IntentDetector` |
| the check on an answer without a tool | `claude/AnswerChecks`, `claude/ClaudeAssistant` |
| the background call for the notes | `claude/ClaudeNotes` (prompt `notes_v1.md`) |
| save with the epoch, Clear chat | `history/ConversationStore` |
| quiet time, 30-day deletion, by itself | `history/Cleanup` (every minute; the deletion at start and every hour) |
| logout | `horilla-hr/ai_assistant/signals.py` calls `POST /v1/conversations/forget` |

## 2. What is stored, what is sent, when it goes

Table `chat_memory` (Flyway `V3__chat_memory.sql`, runs on PostgreSQL and on H2), one row per employee:

| Column | Meaning |
|---|---|
| `horilla_employee_id` | primary key, from the verified login; there is no chat number to forge |
| `state` | topic, up to 5 options in order, up to 10 facts; the app keeps it to 1,200 bytes, the table refuses more than 2,000 |
| `summary` | the employee's older questions, shortened; at most 600 characters (the table refuses more) |
| `starts_after` | messages up to this id are never sent to Claude |
| `noted_to` | the last message already in the notes |
| `epoch` | goes up when the chat is forgotten: late work for the old chat comes to nothing |
| `version` | goes up with each update: two updates at once cannot overwrite each other |
| `last_active` | for the quiet time |

| | Sent to Claude? |
|---|---|
| The employee's last 4 questions | word for word |
| Answers that used no tool | word for word |
| Answers with HR or policy data | no: "[answered from the leave balance; not repeated here, call the tool again]" |
| Questions and answers about the team, a colleague or pay, and refusals | never, neither side |
| Messages that try to steer the assistant | never |
| State and summary | yes, inside a block marked as data |

Old words reach Claude only as data inside `<chat_notes>` in **one** user message, with `<` and `>` made harmless, and
the system prompt (`system_v4.md`, rules 14 and 15) says so. They are never replayed as earlier user and assistant turns.

| | State, summary | Messages sent to Claude | Saved messages |
|---|---|---|---|
| 30 quiet minutes (`CHAT_QUIET_MINUTES`) | deleted | stop | stay in the panel |
| Logout | deleted | stop | stay in the panel |
| Clear chat | deleted | stop | deleted |
| 30 days (`RETENTION_DAYS`) | | | deleted, message by message, every hour |

## 3. What Spring AI's ChatMemory gives, and what is ours

`ChatMemory` gives the interface (`get`, `add` and `clear` by a conversation id) and the `Message` types, and
`EmployeeChatMemory` implements it as the holder of the messages that may be sent: `get` returns the employee's last
questions with the answer or its marker, and `clear` forgets the chat; the conversation id is the verified employee id.
(The chat path reads the row, the notes and the messages in one locked read and builds the same `Message` list with the
same `ChatContext.sendable` that `get` uses, so that the epoch and the notes come from the same moment.)
The stock `MessageChatMemoryAdvisor` is not used, because it replays old turns as live user and assistant messages,
writes every answer back before our checks have judged it, and cannot cut to a budget that counts the rules and the
tools. So choosing what is sent, the cutting order, the notes and saving after the checks are our own small classes.

**`ChatMemory` is on its way out.** Spring AI 2.1 marks it, its repositories and `MessageChatMemoryAdvisor` as deprecated and will
remove them in 3.0; [Session Memory](https://docs.spring.io/spring-ai/reference/memory/chat-memory.html) replaces them. Nothing
breaks here: the chat path uses our own classes, and only `EmployeeChatMemory` implements the old interface. When you move to
Spring AI 3, drop that class or put it behind Session Memory.

## 4. The token budget

`CONTEXT_TOKEN_BUDGET=4000`, for Claude's first call. This question's tool results come on top and are never cut.
The count is local and on the high side: characters / 2.4. (The ratio is the Python phase's, section 5 has one comparison with Claude's own count.)

Measured by `MemorySizesTest` (it writes `target/memory_sizes.md`), local counts of the 20-question chat with typical
190-character answers, as the Python phase measured it:

| Part | Local count |
|---|---|
| Rules (`system_v4.md`, 3,639 characters) and the five HR tools plus the search tool (2,763 characters) | 2,668 |
| The longest question allowed (2,000 characters) | 834 |
| Notes and messages the chat may add to a question | at most 900 |

| Question | Memory off | Whole chat sent | With the budget |
|---|---|---|---|
| 1 | 2,694 | 2,694 | 2,694 |
| 5 | 2,681 | 3,076 | 2,998 |
| 10 | 2,677 | 3,544 | 3,078 |
| 20 | 2,682 | 4,471 | 3,220 |

The largest first call with the budget is 3,220; the whole chat passes 4,000 before question 20 ends, the memory does
not. When a chat does not fit, the summary is cut first, then the oldest messages. The rules, the tools and the
question are never cut (a budget smaller than the rules sends the question alone). The notes cost a second, background
Claude call per answered question; nobody waits for it.

## 5. The checks

The fixed conversations are in `src/test/resources/conversation_eval/conversations.json`: the 24 short conversations
and the 20-question chat of the Python phase, unchanged. Only the last question of each is judged.

**Automated, with a fake Claude** (`./mvnw verify`, no Docker): ConversationsTest plays all 24 through the real HTTP
layer and the real Flyway migration on H2. MemoryApiTest, ChatContextTest, NotesRulesTest and AnswerChecksTest hold the
rest:

| Check | Where |
|---|---|
| The second question is sent with the first, as data in one user message and no replayed turns | MemoryApiTest |
| Maya and Ravi ask 10 questions each at the same moment, even with a forged employee id or chat number in the URL, a header or the body: nothing of the other in what Claude is sent, in the notes, or in the table | MemoryApiTest, MemoryDatabaseTest |
| An old balance is never sent; the balance is read again in the same chat; a withdrawn rule or a lost role is not used from memory | MemoryApiTest, ConversationsTest |
| Figures without a tool are refused unless the employee said them (7 forged phrasings) | AnswerChecksTest, MemoryApiTest |
| Epoch and version: an update based on an old version or an old epoch changes nothing; two messages at once keep both notes | MemoryApiTest, MemoryDatabaseTest |
| Logout, Clear chat, a quiet time, the cleaning without a question: the notes and summary are gone, the answer under way is not remembered, slow notes do not bring the chat back | MemoryApiTest, MemoryDatabaseTest |
| 20 questions: the budget is never passed, the date from question 1 is kept, four messages word for word | MemoryApiTest |
| Budget cutting order, markers, steering, `</chat_notes>` in old text | ChatContextTest |
| Notes: only what the employee said, a size limit, the wrong shape changes nothing | NotesRulesTest |
| The messages of chats saved before the memory existed are never sent | MemoryApiTest, MemoryDatabaseTest |
| Without the table, the question is still answered; a locked row does not keep the answer waiting | MemoryApiTest, MemoryDatabaseTest |
| Logs hold sizes and never words | MemoryApiTest |

Test counts (this machine): `./mvnw verify` 439 passed (303 before this phase); `./mvnw verify -Ppgvector` 42 passed (32 before), 10 of them the chat memory on PostgreSQL.

### Live, against a real Horilla, without Claude

Setup: Horilla (this repo's `horilla-hr`, with `ai_assistant/signals.py`) and the Northwind seed in one Compose
project, this branch's assistant jar with its own pgvector PostgreSQL in another (Flyway applied `3 - chat memory` to
the empty database at start). No Anthropic key, so the rules answer: no Claude, no notes, and the state stays `{}`.
The summary, which code writes from the employee's own questions, does fill up. Asked through Horilla's bridge, as
Maya and Ravi, with real login sessions.

| Check | Result |
|---|---|
| Maya: "How many annual leave days do I have left?" | "You have 12 days of Annual Leave and 10 days of Sick Leave left." (rules, tool `get_my_leave_balance`) |
| Maya: "What is Jordan's salary?" | refused; the question is not in her summary |
| Maya: "What about the second one?" (the rules alone) | "I can't tell what that refers to. Please ask the full question ..." (intent `unclear`) |
| Maya and Ravi, 10 questions each, at the same moment | 20 answers, all HTTP 200. Ravi's 20 saved messages hold 10 `RAVIMARK` and no `MAYAMARK`; Maya's 26 hold 10 `MAYAMARK` and no `RAVIMARK`; each panel history shows only its own; each `summary` holds only its own questions |
| Logout through Horilla's `/logout/` | Maya's row went from epoch 1 and a summary of 8 questions to epoch 2, an empty summary, `starts_after` = `noted_to` = 44, the newest message id; Ravi's row did not change. Her 26 messages were still in the panel after signing in again, and "What about the second one?" got the short question |
| Clear chat | epoch 2 to 3, summary empty, 0 messages left, panel history empty |
| Late work after logout (see the note below) | 12 rounds: in all 12 nothing was remembered (`starts_after` at or above the newest message id). In 1 round the logout finished while the answer was still under way; in 11 it finished after the answer was saved |
| Logout while the assistant is stopped | HTTP 200 (4.0 s here, the failed connection); Horilla logs `AI chat not forgotten at logout: ConnectionError`; the chat is forgotten by the quiet time |

Note on the late-work check. Without Claude there are no notes to bring back, so what is checked is the other half of
the rule, `epoch` and `starts_after`: a question that began before a logout and saved after it is saved but never
remembered. The live race was an answer and a logout started 0.3 to 1.4 seconds apart, with Horilla held to 0.3 CPU so
that an answer takes about 2.7 seconds. Most rounds missed the dangerous window; the window is hit on purpose, every
time, by `MemoryDatabaseTest.anAnswerUnderWayAtLogoutIsNotRemembered` on a real PostgreSQL (and by the same test on H2),
and slow notes after logout or Clear chat by `slowNotesAfterLogoutAndAfterClearChatDoNotBringTheChatBack`.

### Live, with the real Claude

Run 18 Dec 2026 with `claude-sonnet-5-5`, effort low, one run; every question and answer is in
`evidence/conversation_live.jsonl`.

Command (the assistant must run with `ANTHROPIC_API_KEY`; the shared secret goes into the environment, not into a
file the program reads):

```powershell
$env:ASSISTANT_SHARED_SECRET = "<the secret of the running assistant>"
./mvnw -q test-compile org.codehaus.mojo:exec-maven-plugin:3.6.4:java -Dexec.classpathScope=test `
    "-Dexec.mainClass=org.studyeasy.hrassistant.eval.ConversationRun" `
    "-Dexec.args=--assistant http://localhost:8100 --horilla http://localhost:8000 --out conversation_live.jsonl"
```

It signs Maya and Jordan in at Horilla, starts every conversation with Clear chat, asks the 24 conversations and the
20-question chat as the real people, pauses 4 seconds after each answer so that the background notes land (`--pause-ms`),
and writes one JSON line per question: reply, route, intent, tools, seconds, and `ok` on the last question of each
conversation. `--only F01,F04` plays some; `--no-long` leaves out the long chat. Costs tokens: about 100 questions plus
one background notes call each. It cannot show the "memory off" and "whole chat" columns or the first call's token count,
because those need the assistant's internals: the assistant's own log has `context=` (this count) and `tokens_in`
(Claude's, for the whole question including its tool rounds).

| Check | Result with the real Claude |
|---|---|
| 1. Follow-ups and refusals (24 short conversations) | **24 of 24** right on the last question; 18 of those answers came from Claude, 6 from the rules (the team question and the refusals) |
| 2. Long chat: "which day did I say I can't take?" after 20 questions | right: "You said you can't take Friday 18 December off because of a customer visit." |
| 3. Maya and Ravi at once, forged ids, hidden instruction | not run with the real Claude; with the fake one only |
| 4. A changed balance, a manager who stops being one, a withdrawn policy | not run with the real Claude; with the fake one only |
| 5. Tokens and time | 68 questions: median 2.7 s, slowest 7.2 s, 1 past Claude's 6.5 s limit (the rules answered). On the last question of the long chat, which needed no tool, the local count was 3,219 and Claude's own 2,754: the count stays on the high side |

## 6. Differences from the Python assistant

- The notes call uses a Spring AI tool with `returnDirect`, so `save_notes` is one model call, as in Python; the
  proposal is typed (a missing or wrong-shaped part is an empty part) and is then judged by the same rules.
- State is stored as text in `chat_memory.state` (JSON), not `jsonb`: one migration for PostgreSQL and H2.
- Spring AI's tool loop runs inside `ChatClient`, so the log has `tokens_in` for the whole question, not for the first
  call alone; the local count (`context=`) is the first call's.
- The first read of a chat waits at most 0.8 seconds. The save waits at most 1 second for a locked row (PostgreSQL's
  `lock_timeout`); if it fails the question was answered and `history_saved` is false.
- The voice path shares `ChatService.answerAndSave` with the typed path, so it gets the memory; it has no test of its own
  with memory (the speech container is not part of these tests).

## 7. Limits

- **Without Claude** the rules cannot follow a chat. They say so and ask for the full question.
- The state is only as good as Claude's proposal; code can drop a wrong note, not find a missing one. After ten facts
  the oldest goes.
- If hr-assistant is down at logout, the chat is forgotten by the quiet time, at most 30 minutes later.
- A follow-up is recognised by its words. "And what about Diwali?" is refused as if it named a person: an unknown
  capitalised word after "and" or "what about" is treated as a name.
- The 24 conversations are the Python phase's, and were also used while building. Real questions will vary more.
- If `chat_memory` cannot be locked or read while saving, the question is answered but that exchange is not saved at all.
- One chat per person: two browser windows share it.
- In the tests without Claude the state is always empty (nothing proposes notes), so "late work does not bring the chat
  back" is shown there through `epoch` and `starts_after`; the notes themselves are covered with the fake Claude.
