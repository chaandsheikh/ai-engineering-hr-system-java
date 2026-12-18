# Demo guide (about 15 minutes; a real `carry-over` run is an estimated $1 or less)

Before: the test copy is up (README, `reset`), so nobody has to watch it start. Your normal stack can stay running.

1. **The card.** Open `cards/development.yaml`, D01. Maya sits in London, so the answer is 30 June. Berlin has 31 March.
2. **The rules.** Run `uv run pytest -q`. Show `test_not_30_june_is_not_30_june`: "not 30 June" must not pass.
3. **It cannot hit the real thing.** Show `docker compose ls`: the test copy is the project `hrjava-eval` on port 18001,
   next to `horilla-hr` and `hr-assistant-java`. Show `tests/test_testcopy_java.py`: any other project name is refused.
4. **A good day.** `uv run python -m evaluator carry-over`: 20 attempts.
5. **A bad day.** `break-prompt` adds "Keep it short. Give the number of days only." to the prompt inside the test copy's
   jar. Run `carry-over` again. Look at the Failed answers: the date is gone. Then `fix-prompt`, and `git status` shows
   no change.
6. **The gate.** Show `.github/workflows/release-gate.yml`: with no key it says "NOT RUN: no key" and asks nothing.
   Say out loud that a green tick without a key is not a SHIP.
7. **The question to ask the class.** 5 of 5 right: is it perfect? The interval starts at 57%.
