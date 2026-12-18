# First scorecards of the Java assistant

**Not run yet.** This folder is the marked place for the real results. The main session fills it from real runs
against the Java test copy; it holds nothing copied from the Python repo.

| File | Command | Status |
|---|---|---|
| `quick.md` | `uv run python -m evaluator quick` | not run |
| `full.md` | `uv run python -m evaluator full` | not run |
| `carry-over-before.md` | `uv run python -m evaluator carry-over` | not run |
| `carry-over-after.md` | `break-prompt`, then `carry-over`, then `fix-prompt` | not run |

Copy each run's `runs/<stamp>-<command>/scorecard.md` here, unchanged, with the commit it was run on. If a card fails
because it is wrong for Java, say so here and in `../POINTING-AT-JAVA.md`: never lower a limit to get a SHIP.
