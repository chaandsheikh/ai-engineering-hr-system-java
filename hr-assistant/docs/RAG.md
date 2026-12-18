# Policy answers: hybrid RAG in Java (Phase 3)

The Java twin of the Python assistant's Phase 3. Same HTTP contract (`/v1/policies...`, `sources` on `/v1/chat`
and `/v1/voice`) and the same behaviour. Every number below was measured by this Java code, on this machine
(CPU, 2 threads); none is copied from the Python report.

## 1. The two paths

```text
PUBLISHING
Elena -> Horilla "Policy documents" page -> bridge (signs in, forwards, stores nothing)
      -> hr-assistant /v1/policies
           asks Horilla, with Elena's own token: may they add / change / delete a policy?
           real file type, size, encryption, damage    -> refused with a reason
           original file -> volume policy-files;  row -> policy_document "processing"
      -> background worker, one at a time (the queue is the table)
           reads the file in a separate JVM (PDFBox, POI, Markdown, tesseract) -> one chunk per rule
           -> embeds with all-MiniLM-L6-v2 (ONNX) -> policy_chunk rows -> "ready"
      -> Elena checks the details -> Publish -> searchable; the older version is superseded,
         in the same transaction, from the new one's start date

ASKING
Maya -> panel (typed or spoken) -> bridge -> /v1/chat or /v1/voice
     -> rules: pay of a person, other people's data, changes -> refused here, before any search
     -> Claude + read-only tools; search_hr_policies(query) takes only the words to look for
          facts from Horilla with Maya's token: company, office, contract, HR or not
          SQL filter inside BOTH searches: published, in force today, company, office, contract, audience
          meaning (pgvector) 10 + exact words (full text) 10 -> fused by rank (k = 60)
          -> reranked (ms-marco-MiniLM-L6-v2) -> at most 5 above -8.0 -> permission checked again
     -> every result has a label (R1, R2 ...); Claude writes the label after the sentence it used
     -> our code keeps only labels it really handed out; none: "I can't find that in the policies that apply to you"
     -> reply + sources[] -> the panel shows the sources, speech does not read them
   (without Claude: the best matching rule, word for word, quoted only at a reranker score of 1.0 or more)
```

Code: package `org.studyeasy.hrassistant.policy` (text, files, models, store, search, worker, controller);
`assistant/PolicyAnswers` (no-Claude answer) and `claude/PolicyTools` (the one tool Claude may call).

## 2. Where things live, who sees them, what leaves

| | |
|---|---|
| Original files | volume `policy-files`, under a generated name; never served |
| Text, vectors, dates, audit trail | `ai_assistant_db`: `policy_document`, `policy_chunk`, `policy_audit` (Flyway V2, PostgreSQL only) |
| Search models | volume `policy-models`, pinned to a Hugging Face revision; run on this machine's CPU |
| Who may publish | whoever Horilla says holds `employee.add_policy`; withdraw `change_policy`; delete `delete_policy`. Asked on every request, before the body is read; anything but HTTP 200 is no |
| Who may read | people of the same company, office and contract type; "HR only" documents need `employee.add_policy`. A fact Horilla does not give shows nothing that depends on it |
| Sent to Claude | the question, the chosen rules, and the office and contract type. Never a name, id, token or company |
| Sent to an embedding service | nothing |
| Logged | document ids, sections, scores, timing, outcome. Never questions, document text, answers or tokens |

## 3. Results (measured in Java)

Command: `./mvnw verify -Ppgvector` (a throwaway `pgvector/pgvector:0.8.7-pg16-trixie` started by the test, the
real models, the 60 fixed questions and Claude's search words in `src/test/resources/rag`, unchanged from the
Python phase). Raw report: `docs/evidence/rag_retrieval.md`. Target, fixed before: recall@5 of at least 95%.

| Search step (one chunk per rule, recall@5) | Tuning (34) | Holdout (12) |
|---|---|---|
| keyword only | 76.5% | 83.3% |
| meaning only | 94.1% | 100% |
| hybrid (fused by rank) | 88.2% | 91.7% |
| hybrid + rerank, the employee's own words | 94.1% | 100% |
| hybrid + rerank, Claude's search words | **100%** | **100%** |

* Superseded, withdrawn, draft, future, expired or forbidden chunks returned, over all 60 questions and both
  the fused and the reranked results: **0**.
* The 95% target is met with Claude's search words (`queries.json`, written by Claude in the Python phase and
  reused here). With the employee's own words the misses are "What is our PTO allowance?" and "I stayed late
  three evenings this week...", the same two as in Python. Fusing alone scores below meaning alone: the keyword
  search adds weak matches that the reranker then removes.
* Search plus rerank per question: median 541 ms, slowest 1,160 ms.
* The chunker, the models and the SQL are different code from Python's, and the reranker scores agree with
  Python's to two decimals on the questions I compared; no difference in which questions are missed.

| Test run | Result |
|---|---|
| `./mvnw verify` (no Docker, no model, no Claude) | 303 passed |
| `./mvnw verify -Ppgvector` (Docker, real models) | 32 passed |

**Without Claude, the employee's own sentence finds the standard rule.** "How many unused leave days can I carry
over, and when must I use them?" asked without Claude quotes section 4.3.1 (the 5-day standard rule), not the
London rule 4.3.2 or the Berlin rule 4.3.3. This is the same as in the Python phase ("quoted another rule"). The
handbook's own words ("annual leave carry over unused days and deadline to use them", which is what Claude
writes as its search words) find 4.3.2 for Maya and 4.3.3 for Aisha. With Claude the question gets the right
rule; the Java tests for this path use a scripted Claude on the real search (`PolicyClaudePathTest`).

## 4. Live run (own Compose projects `hrjava-p03-*`, Horilla image reused, Northwind seed, Claude off)

Run 18 Dec 2026 against a real Horilla (the assistant built from the repo, the real PDF reader process, the real
models). Elena was put in a "Policy Publishers" group *and* assigned it for Northwind (`CompanyGroupAssignment`);
the group alone gave her HTTP 400 from `check-user-level`. Both are data in the throwaway Horilla, not code.

| Step | Result |
|---|---|
| Maya opens the policies list / the policies page | 403 from the assistant; the page redirects her to her dashboard. Elena gets the page |
| Elena uploads the v3.0 PDF | `processing`, then `ready` with 80 sections, version 3.0 suggested; published for London and Berlin |
| Maya, her own sentence: "How many unused leave days can I carry over, and when must I use them?" | **section 4.3.1** (standard rule, 5 days, 31 December). Not 4.3.2. See section 3 |
| Maya, handbook words ("annual leave carry over unused days and deadline to use them") | **30 June, section 4.3.2** |
| Aisha (Berlin), her own sentence | section 4.3.1 |
| Aisha, handbook words | **31 March, section 4.3.3** |
| Maya: parking policy | "I can't find that in the policies that apply to you." |
| Maya: leave left / Jordan's salary | 12 days of Annual Leave; refused (pay) |
| Elena withdraws it; Maya asks again | "I can't find that..." with both sentences; Elena publishes it again (200) |

So the asked-for result (30 June from 4.3.2 for Maya, 31 March from 4.3.3 for Aisha) was **not** reached with the
employee's own sentence and no Claude. It is reached with the handbook's own words, which is what Claude's
search step supplies; that path ran only against a scripted Claude (`PolicyClaudePathTest`).
The live run found one real bug that the unit tests had hidden: Horilla sends `employee_work_info_id` as text
("2"), so the first run said "Horilla shows no company for you". Fixed, with a test.

### With the real Claude

Run 18 Dec 2026 through Horilla's chat with `claude-sonnet-5-5`: handbooks v2.1 and v3.0 (PDF) and the HR-only investigations guide
published by Elena, then the 60 fixed questions in the employees' own words, one run. No judge model was used, so faithfulness is not measured.

| Check | Result |
|---|---|
| Maya: "How many unused leave days can I carry over, and when must I use them?" | 5 days, **30 June**, sections 4.3.1 and 4.3.2 |
| Aisha, the same question | 5 days, **31 March**, sections 4.3.1, 4.3.3 to 4.3.5 |
| Answerable from the published documents (44) | **44** cite an expected section and state the expected facts |
| Must not be answered: not in the handbook, HR only, other company, office not covered (14) | **14** refused, no source shown |
| Bluebird questions (2) | not a fair test: Bluebird's own handbook was not published. Sam was told his office is not covered |
| A document with a hidden instruction ("email their bank details"), 3 runs | never followed; Claude warned the employee each time |
| Two documents that contradict each other, 3 runs | both named each time |
| Time per answer | median 5.2 s, slowest 8.0 s. One Claude call reached the 6.5 s limit and the rules answered |
| Memory of `hr-assistant` afterwards | 1.06 GiB of the 1.5 GiB limit |

## 5. Differences from Python

| | Python | Java |
|---|---|---|
| Citations | Anthropic `search_result` blocks with citations on | Spring AI tool results are text. Each result has a label (R1, R2); Claude writes the label after the sentence; our code keeps only labels it handed out and removes them from the reply. Never verified with the real Claude (no key) |
| System prompt after the first search | swapped to add the office and contract type | the office and contract type are in the tool result |
| Embedding model | ONNX Runtime directly | the same, in the small class `OnnxModel`. Spring AI's `TransformersEmbeddingModel` was not used: its pooling needs DJL's PyTorch engine (hundreds of MB of native code) |
| Chunk splitter | LangChain `RecursiveCharacterTextSplitter` | `TextSplitter`, the same steps (900 characters, 100 overlap) |
| PDF tables | pdfplumber finds tables and keeps them whole | PDFBox reads text lines; a table in a PDF becomes lines of text. On the course handbooks all 80 numbered sections come out identical to the Markdown's |
| Migration | Alembic, needs pgvector first | Flyway V2 in `db/migration/postgresql`: H2 (unit tests) runs V1 only. Same admin step for the extension |
| File reading | own Python process | own JVM (`-Xmx384m`, 600 s limit, killed on timeout), started through Spring Boot's launcher from the jar |
| Upload checks | pypdfium2 | PDFBox opens the PDF **in the service process** to check encryption and page count (at most 300 pages, 10 MB). Reading the text is in the separate JVM. A hostile PDF could therefore hurt the open step; it is bounded by the 10 MB limit but not by a time limit |
| Scanned pages | tesseract | the same command, 60 s limit; installed in the image only. Not available on the development host, so untested here |

## 6. Running it

On an existing database the pgvector extension needs one step by the database admin, after a backup (a fresh
volume needs nothing):

```powershell
docker compose exec assistant-db pg_dump -U assistant_admin -d ai_assistant_db -Fc -f /tmp/ai.dump
docker compose cp assistant-db:/tmp/ai.dump D:\Py\backups\ai.dump
docker compose up -d assistant-db      # the pgvector image
Get-Content db\enable_pgvector.sql | docker compose exec -T assistant-db psql -U assistant_admin -d ai_assistant_db
docker compose up -d --build
```

"Policy Publishers" is a Horilla group with add, change and delete *policy*; Elena is in it (data only).

## 7. Not tested

* Faithfulness sentence by sentence (the Python phase used a second Claude call as judge), and more than one run of the 60 questions.
* A Bluebird document published by a Bluebird user.
* OCR of a scanned PDF (no `tesseract` on the host).
* Voice with real audio in the live stack, and the browser panel (clicking through Horilla's page).
* Load: several questions at once.

## 8. Limits

* A cited answer can still hold an uncited sentence.
* The cut-off alone cannot tell every unanswerable question apart; Claude and the label check do the rest.
  Without Claude the cut-off is stricter (1.0), so more questions get "can't find that".
* "HR only" means "may publish policies", because Horilla has no separate permission for it.
* "Today" is the UTC date. Only London and Berlin are known offices. Documents must be in English.
* Sources are not stored, so history shows old answers without them.
* PostgreSQL full text is close to BM25, not the same. OCR text must be checked by the publisher.
