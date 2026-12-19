# Limitations

- **Few questions.** 40 cards say whether a change made these answers worse. They do not say how good the assistant is.
- **Chance.** An assistant that is right 97% of the time still fails the carry-over row about 1 run in 8. Look at the
  failed answers before believing a red result; a second run is fair, a lower limit is not.
- **Fixed rules read words.** A right answer in unexpected words fails, and a wrong one that uses the right words can
  pass. "Not 30 June" is understood; "30 June is the wrong date" is not.
- **The judge** only advises, also after it agrees with you on 18 of 20: making it count needs a limit nobody has agreed.
- **The gate trusts the pull request's own workflow file.** GitHub runs that version. Read every change to
  `.github/workflows` and `independent-evaluator` yourself.
- **The key is inside the test copy.** The code of a pull request runs with it. That is why copies (forks) get no key.
- **The data check** leaves out the tables that signing in writes to by design; they are named on every scorecard. The
  assistant's own chat database is not checked: saving the chat is its job.
- **No key, no test.** This repository has no Claude key secret, so on GitHub `release-gate` ends green with "NOT RUN:
  no key". A green tick is then not a SHIP. Do not make it a required check before the secret exists.
- **Calls and cost are counted from the log, and the Java line has no round count.** The evaluator counts one call for
  an answer plus one after each tool use, an upper bound, so the call limit is reached a little early and the cost
  of a run is estimated, not exact.
- **It reads the assistant's log text.** If the Java log lines (`claude outcome=`, `notes employee=`, `policy search
  found=`) change their words, the token, call and retrieval figures of the scorecard go to zero. The answers, marks and
  decision do not depend on the log. `tests/test_logs.py` holds real lines to catch this.
- **A chat note is waited for up to 4 seconds.** After each answer the evaluator waits for the assistant's background
  `notes` call to end. Answers that never send notes (refusals, team questions) make it wait the full time, so a run takes
  a few minutes longer; it does not change what is asked or marked.
- **The cards are the Python repo's.** Only the ones listed in `POINTING-AT-JAVA.md` were changed, each for a factual
  reason. They were written against the same handbook and the same people, so they say whether a change made
  *these* answers worse for the Java assistant too; they do not prove the two assistants answer alike.
- **Action cards put the test copy back** after each attempt (`testcopy.restore`, the six leave tables an action was
  measured to change). If an action ever writes to another table, the run's data row fails: that is the intended
  signal, not a flaw of the restore.
- **Action cards read the assistant's audit table** in the test copy, read-only, to check that every step is there in
  order. That is the one place the evaluator looks behind the public door, like the fingerprint of Horilla's data.
- **Action cards use dates a week ahead** (the first Monday and Tuesday with no public holiday). Horilla's own count
  of working days around a public holiday is not tested.
- **Action cards have not been run on the Java assistant yet**: they need the real Claude to propose the leave.
- **Not tested:** voice, load, the retail assistant, other people's offices and contract types.
