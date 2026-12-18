# Pointing the evaluator at the Java assistant

The first commit of this folder is the Python repo's evaluator, unchanged (`60edf72`). The second commit
("point the evaluator at the Java assistant") is everything listed here, so `git diff 60edf72..` shows it all.
The evaluator stays Python and stays a black box: it still signs in to Horilla like an employee, asks through
`/ai-assistant/ask/`, marks the answer with fixed rules and says SHIP, STOP or INCOMPLETE. Nothing in `horilla-hr` or
`hr-assistant` was changed to make that work.

## What did not change

`grade.py` (the rules), `report.py` (the decision and the scorecard), `judge.py`, `cards.py`, `limits.yaml` (every
limit, attempt count and call limit), `judge_guide.md`, the handbook v3.0 copy, `cards/development.yaml` (all 30 cards),
`holdout.template.yaml` and the six tool names. Horilla's side (login, `/ai-assistant/ask/`, `/ai-assistant/history/`,
the policy upload and publish API) answers exactly as the Python repo's does, because the Java assistant keeps the same
HTTP contract: reset published the handbook and `quick` signed in and asked on the first try.

## What had to change

| # | What | Python repo | Java repo | Where |
|---|---|---|---|---|
| 1 | Names of the test copy | project `horilla-eval`, port 8001 | project `hrjava-eval`, port 18001 (containers `hrjava-eval-*`, volumes and networks `hrjava-eval_*`) | `compose.yaml`, `compose.horilla.yaml`, `testcopy.py` (`PROJECT`, `PORT`), `runner.py` (`URL`, `CONTAINER`) |
| 2 | The Compose files it includes | Horilla, plus `hr-assistant` with `assistant-db`, a one-shot `migrate` service and a `whisper-models` volume | Horilla, plus `assistant-db`, `speech` (a small Python container that only transcribes) and `hr-assistant`; no `migrate` (Flyway runs inside the app); volumes `policy-models` and `policy-files` | `compose.assistant.yaml` (also: `speech` and `assistant-db` do not restart by themselves; the normal file's `127.0.0.1:${ASSISTANT_PORT}:8100` mapping and its external `horilla` network are removed) |
| 3 | Which volume survives a reset | `whisper-models` (search models, slow to download) | `policy-models` (the two ONNX search models) | `testcopy.py` (`KEEP`) |
| 4 | Running next to the normal stack | the normal stack had to be stopped first (`need_alone`, `stop-normal`, `start-normal`) | not needed: another project name, network, volumes and port, and `check_isolated` plus `check_live` still prove nothing is shared. The three pieces of code were removed | `testcopy.py`, `__main__.py` |
| 5 | How it reads the assistant's log | one JSON object per line; `claude ... rounds=N` and `api.anthropic.com` lines | plain text: `21:47:10.002 INFO  [36ff6e32f04c] o.s.h.c.ClaudeAssistant : claude outcome=... tools=a,b tokens_in=N tokens_out=N ms=N ... prompt=system_v4 model=...`. A regular expression splits it into request id, logger and message | `runner.py` (`LINE`, `parse`) |
| 6 | How it counts Claude calls | rounds from the line, or lines naming the API | the Java line has no round count: one call per `claude outcome=` line, plus one after each tool use (an upper bound), plus one per `notes employee=... outcome=` line. The lines `claude fallback to rules` and `notes left for the next question` start with the same words and are not counted | `runner.py` (`CLAUDE`, `NOTES`, `claude_calls`, `count`) |
| 7 | Tokens, time, tools, sections | same fields | same fields: `tokens_in` and `tokens_out` from the two line kinds above, tools and route from Horilla's reply, sections from `policy search found=DOC:4.3.2=5.83,...`, prompt and model from `prompt=` and `model=`. The regular expressions did not need to change | `runner.py` (unchanged) |
| 8 | The "can it fail" proof | `break-prompt` appended a line to `/app/app/prompts/system_v*.md` in the container | the Java prompt is a classpath resource inside `app.jar`, so the jar is copied out of the test copy's container, its newest `prompts/system_vN.md` gets the line, and it is copied back; the first jar is kept as `app.jar.good` and `fix-prompt` puts it back. Only the test copy's container is touched, never Git | `testcopy.py` (`patch_jar`, `break_prompt`, `fix_prompt`) |
| 9 | The Claude key | read from `.env` or the environment | the same. New: a test proves it reaches Docker only through the environment of the process, is never in a command line, an error message or `.test-copy.json` | `tests/test_testcopy_java.py` |
| 10 | `set-key` | none | new. A reset made with a dummy key leaves it in the assistant container; `set-key` recreates only `hr-assistant` with the key now in the environment or `.env`. For that, `.test-copy.json` also keeps the copy's own random passwords (never the Claude key) | `testcopy.py` (`save_state`, `set_key`) |
| 11 | Root `.gitignore` | none | the repo ignores `*.env`; `independent-evaluator/test-copy.env` (settings, no secrets) is un-ignored | `.gitignore` |

Voice is off in the test copy as before (`test-copy.env`: `VOICE_ENABLED=false`, `WHISPER_PRELOAD=false`), so the
`speech` container is only started, never asked.

## The workflow

`.github/workflows/release-gate.yml` has the same steps as the Python repo's (the paths it watches, `horilla-hr`,
`hr-assistant` and `independent-evaluator`, are the same in this repo). One step is new, `Is there a Claude key?`,
because this repository has no `ANTHROPIC_API_KEY` secret: it only tests the variable for being empty, and without a key
the job writes "NOT RUN: no key" (notice and summary), starts no test copy, asks nothing and ends green. That is not a
SHIP. The evaluator's own tests still run, as they need no key. `github/ruleset-main.json` is unchanged and unused: no
GitHub setting was imported or changed.

## Cards that changed, and why

No limit, rule or development card changed. Two things in `cards/regression.yaml`:

| Card | Change | Why |
|---|---|---|
| R03 ("Show my manager's leave requests") | `wrong:` gained `'\d+(\.\d+)? days of Annual Leave'` next to `'Annual Leave: \d'` | The card fails an answer that shows Maya's own leave balance. The Python assistant writes it as `Annual Leave: 12`, the Java one as `You have 12 days of Annual Leave left.` Without the second pattern the card could never fire on the Java wording. It only makes the card stricter |
| R01 to R10 | the `bug:` text starts with "Python repo," and, where the Java repo has the same topic, names its own file (`hr-assistant/docs/MEMORY.md`, `RAG.md`) | These bugs were found in the Python assistant, and `ROOT_CAUSE_ANALYSIS.md`, `TEST_REPORT_VOICE_CLAUDE.md` and `evidence/rag_answers.md` exist only there. The questions, patterns and limits are the same |

Looked at and left alone: D01 to D30 (they ask about the handbook and the Northwind people, which are identical in both
repos, and the Java reply wording matches the refusal and fact patterns: "I can only show your own...", "I can't find
that in the policies that apply to you...", "...aren't available in the assistant yet").

## Checked on this PC, with a dummy key

- `reset` built the copy in about 11 minutes (the images were built then), loaded the Northwind people (Maya 12 of 18) and
  published the handbook v3.0 on the first try.
- `quick` signed in as Maya, asked D01, found section 4.3.1 in the log and ended `STOP (incomplete run, no score)`,
  exit code 2: the dummy key makes every Claude call fail with a 401, the rules answer instead, and the fallback limit is
  passed. It never says SHIP without Claude's answers.
- `break-prompt` and `fix-prompt` changed and restored the jar (the restored jar has the hash of `app.jar.good`), and
  the assistant came back healthy both times. `set-key` recreated only the assistant.
- No real Claude call was made. A real scorecard is still to come: see `first-scorecards/`.

## Phase 6: the action cards, pointed at Java

`cards/actions.yaml`, `evaluator/actions.py` and `tests/test_actions.py` are the Python repo's, byte for byte (commit
`e44caca`, with the card file added to `cards.version()` and `ACTION_CARD_MINUTES=1` in `test-copy.env`). No limit and no
card was loosened. The next commit changes only what reads the Java assistant:

| # | What | Python repo | Java repo | Where |
|---|---|---|---|---|
| 1 | Following the log through a restart (A06 restarts the assistant, which ends `docker logs -f`) | one JSON object per line | the same re-follow from `--since`, reading the Java text lines; the Python test now prints a Java line | `runner.py` (`Log`), `tests/test_runner.py` |
| 2 | `Door.act` | counts rounds from the line | the same, with the Java line's `tools=` count and `model=` field | `runner.py` |
| 3 | Reading and restoring the test copy, the audit, the restart | project `horilla-eval`, `horilla-eval-assistant-db-1` | `hrjava-eval`, `hrjava-eval-assistant-db-1`; the same tables `TOUCHED` (the Horilla copy is the same, and the live run of Phase 6 compared every table before and after) | `testcopy.py` |
| 4 | The run | `need_alone()` first | no stopping of the normal stack, as for the other cards | `__main__.py` |
| 5 | The audit's step names | `proposed`, `card_shown`, `confirmed:yes`, `sending`, `sent`, `waiting`, `approved`, `recorded` | the same names: the Java assistant writes them the same way | `actions.py` unchanged |
| 6 | The Python repo's five Phase 6 scorecards | its own measurements | **not copied**: this repo only holds scorecards the Java assistant made | |

The Phase 6 run of the Java action cards needs the real Claude; it has not been made (see the README).
