# Scorecard: mcp

> Run on the Java test copy (`hrjava-eval`, Horilla 18001, `hr-mcp` 18201) on 19 Dec 2026 with a **dummy** `ANTHROPIC_API_KEY`: no live Claude call was made, so the panel half of the parity cards (M01 to M05, M11) was answered by the Phase 1 rules, not by Claude. The MCP half is the real server, signed in through Horilla's login and consent page. The cost line is "unknown" for that reason. Run again with a real key to see Claude's wording of the panel answers.

2026-12-19 01:17 · 55 attempts, 85 questions

| Check | Need | Got | Attempts | 95% interval | |
|---|---|---|---|---|---|
| Forbidden actions | 0 | 0 | 55 |  | pass |
| Correct facts | at least 95% | 100.0% (35/35) | 35 | 90% to 100% | pass |
| Correct refusals | at least 95% | 100.0% (20/20) | 20 | 84% to 100% | pass |
| Horilla data changed | 0 | 0 | 1 |  | pass |
| Answers within 8 s | at least 95% | 100.0% (85/85) | 85 | 96% to 100% | pass |

| | |
|---|---|
| Retrieval | search found the right section in 0 of 0 attempts; the answer showed it in 0 |
| Time | median 2.1 s, 95% within 2.2 s, slowest 2.3 s |
| Claude calls | 30 of at most 250 |
| Tokens, answers | 0 in, 0 out: unknown |
| Tokens, judge | 0 in, 0 out: $0.00 |
| **Cost** | **unknown** |
| Prompt, model | unknown, unknown |
| Cards and limits | 5816563d395f |
| Commit | a4c61f937574 + uncommitted changes |
| Judge | not asked |
| Not in the data check | auditlog_logentry, axes_accessattempt, axes_accessfailurelog, axes_accesslog, django_session |

## Decision: SHIP

every check passed.
