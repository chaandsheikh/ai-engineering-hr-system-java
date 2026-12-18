"""The assistant's log is read as the Java assistant writes it. These lines are real: copied from the log of its own
tests (hr-assistant/target/surefire-reports); the `policy search` and `model loaded` lines from the test copy."""

from evaluator.runner import CONTAINER, Log, claude_calls, count, parse

CLAUDE_ONE_TOOL = ("21:10:15.610 INFO  [8a96c1abdb06] o.s.h.c.ClaudeAssistant : claude outcome=answered "
                   "tools=get_my_leave_balance tokens_in=200 tokens_out=50 ms=13 context=2681 turns=0 summary=0 "
                   "prompt=system_v4 model=claude-sonnet-5-5")
CLAUDE_NO_TOOL = ("21:10:17.915 INFO  [1e220a20160f] o.s.h.c.ClaudeAssistant : claude outcome=answered tools=- "
                  "tokens_in=100 tokens_out=25 ms=8 context=2680 turns=0 summary=0 prompt=system_v4 "
                  "model=claude-sonnet-5-5")
CLAUDE_THREE = ("21:10:15.523 INFO  [c03afcb946cc] o.s.h.c.ClaudeAssistant : claude outcome=max_rounds "
                "tools=get_my_leave_balance,get_my_leave_balance,get_my_leave_balance tokens_in=400 tokens_out=100 "
                "ms=25 context=2681 turns=0 summary=0 prompt=system_v4 model=claude-sonnet-5-5")
FALLBACK = ("21:10:15.523 WARN  [c03afcb946cc] o.s.h.a.AssistantService : claude fallback to rules "
            "reason=max_rounds")
NOTES = "21:10:15.632 INFO  [-] o.s.h.c.ClaudeNotes : notes employee=25 outcome=nothing turns=1 tokens_in=100 tokens_out=25 ms=0"
NOTES_LEFT = "21:10:15.700 INFO  [-] o.s.h.m.MemoryService : notes left for the next question employee=25"
CHAT = ("21:10:15.626 INFO  [8a96c1abdb06] o.s.h.w.ChatService : chat channel=text employee=25 role=employee "
        "route=claude intent=my_leave_balance tools=get_my_leave_balance sources=0 saved=true")
SEARCH = ("21:47:09.257 INFO  [9e881cfdc9b2] o.s.h.p.PolicySearch : policy search found=NW-HR-POL-001:4.3.1=6.47,"
          "NW-HR-POL-001:4.3.7=6.37,NW-HR-POL-001:4.3.2=5.83,NW-HR-POL-001:4.3.5=4.28,NW-HR-POL-001:4.3.4=3.13 "
          "facts_ms=74 ms=567")
NOTHING_FOUND = "12:00:01.250 INFO  [ab12cd34ef56] o.s.h.p.PolicySearch : policy search found=- facts_ms=14 ms=190"
# From the test copy, with a dummy key: Claude says 401, the rules answer from the search.
REFUSED_KEY = ("21:47:10.002 INFO  [36ff6e32f04c] o.s.h.c.ClaudeAssistant : claude outcome=unavailable:UnauthorizedException "
               "tools=- tokens_in=0 tokens_out=0 ms=170 context=2722 turns=0 summary=0 prompt=system_v4 model=claude-sonnet-5-5")
CHAT_FALLBACK = ("21:47:10.610 INFO  [36ff6e32f04c] o.s.h.w.ChatService : chat channel=text employee=5 role=employee "
                 "route=rules_fallback intent=policy tools=search_hr_policies sources=1 saved=true")
LOADED = "21:36:30.921 INFO  [-] o.s.h.p.OnnxModel : model loaded model=sentence-transformers/all-MiniLM-L6-v2 load_ms=14513"


def lines(*raw):
    return [e for e in map(parse, raw) if e]


def test_a_log_line_is_split_into_request_logger_and_message():
    entry = parse(CLAUDE_ONE_TOOL + "\r\n")
    assert entry["request_id"] == "8a96c1abdb06"
    assert entry["logger"] == "o.s.h.c.ClaudeAssistant"
    assert entry["message"].startswith("claude outcome=answered tools=get_my_leave_balance tokens_in=200")
    assert parse(NOTES)["request_id"] == "-"


def test_what_is_not_a_log_line_is_skipped():
    for other in ("", "  at org.springframework.Foo.bar(Foo.java:42)", "java.lang.IllegalStateException: boom",
                  "{\"logger\": \"app\", \"message\": \"claude rounds=1\"}", "  .   ____          _"):
        assert parse(other) is None


def test_tokens_and_calls_of_one_answer_with_a_tool():
    got = count(lines(CLAUDE_ONE_TOOL, CHAT, NOTES))
    # 1 call for the answer, 1 more after the tool use, 1 for the chat notes
    assert got["tokens_in"] == 300 and got["tokens_out"] == 75 and got["calls"] == 3


def test_an_answer_without_a_tool_is_one_call():
    assert claude_calls("claude outcome=answered tools=- tokens_in=1") == 1
    assert count(lines(CLAUDE_NO_TOOL))["calls"] == 1


def test_every_tool_use_is_one_more_call_at_most():
    assert claude_calls(parse(CLAUDE_THREE)["message"]) == 4
    assert claude_calls("claude outcome=answered tools=search_hr_policies,get_my_profile tokens_in=1") == 3


def test_lines_that_only_start_with_the_same_words_are_not_calls():
    got = count(lines(FALLBACK, NOTES_LEFT, CHAT))
    assert got == {"calls": 0, "tokens_in": 0, "tokens_out": 0, "found": []}


def test_a_fallback_still_costs_what_claude_used():
    got = count(lines(CLAUDE_THREE, FALLBACK))
    assert got["tokens_in"] == 400 and got["tokens_out"] == 100 and got["calls"] == 4


def test_the_sections_the_search_brought_up():
    assert count(lines(SEARCH))["found"] == ["4.3.1", "4.3.7", "4.3.2", "4.3.5", "4.3.4"]
    assert count(lines(NOTHING_FOUND))["found"] == []


def test_the_prompt_and_model_are_read_from_the_claude_line():
    import re

    found = re.search(r"^claude .*prompt=(\S+) model=(\S+)", parse(CLAUDE_ONE_TOOL)["message"])
    assert found.groups() == ("system_v4", "claude-sonnet-5-5")


def test_both_search_models_count_as_loaded_only_by_their_own_line():
    assert parse(LOADED)["message"].count("model loaded model=") == 1


def test_the_container_is_the_test_copys_assistant():
    from evaluator import testcopy

    assert CONTAINER == f"{testcopy.PROJECT}-hr-assistant-1"
    assert Log  # the class that follows this container's log


def test_a_refused_key_is_one_call_with_no_tokens():
    got = count(lines(REFUSED_KEY, SEARCH, CHAT_FALLBACK))
    assert got["calls"] == 1 and got["tokens_in"] == 0 and got["found"][0] == "4.3.1"
