"""The release-gate workflow: it must end cleanly without a key, and never print one."""

import re
from pathlib import Path

import yaml

WORKFLOW = Path(__file__).parents[2] / ".github" / "workflows" / "release-gate.yml"
text = WORKFLOW.read_text(encoding="utf-8")
steps = yaml.safe_load(text)["jobs"]["release-gate"]["steps"]


def step(name):
    return next(s for s in steps if s.get("name") == name)


def test_a_key_check_comes_first_and_says_not_run():
    check = step("Is there a Claude key?")
    assert steps.index(check) < steps.index(step("Start the test copy"))
    assert "NOT RUN" in check["run"] and "not a SHIP" in check["run"]
    assert "present=no" in check["run"] and "exit 1" not in check["run"]


def test_everything_that_needs_the_key_waits_for_the_check():
    for name in ("Start the test copy", "Ask the questions", "Show the scorecard"):
        assert "steps.key.outputs.present == 'yes'" in step(name)["if"], name


def test_the_evaluators_own_tests_do_not_need_the_key():
    own = step("The evaluator's own tests")
    assert "key" not in own["if"] and "ANTHROPIC" not in str(own.get("env", {}))


def test_the_secret_is_only_passed_through_env_and_never_echoed():
    assert "${{ secrets.ANTHROPIC_API_KEY }}" in text
    for line in text.splitlines():
        if "secrets." in line:
            assert re.match(r"\s+ANTHROPIC_API_KEY: \$\{\{ secrets\.ANTHROPIC_API_KEY \}\}$", line), line
        if re.match(r"\s+(echo|printf|cat|env|set -x)\b", line):
            assert not re.search(r"\$\{?ANTHROPIC_API_KEY", line) and "set -x" not in line, line  # the name, never the value


def test_pull_request_event_only_and_read_only_permissions():
    assert "pull_request_target" not in text and "contents: read" in text and "self-hosted" not in text


def test_the_ruleset_is_a_file_nobody_imported():
    assert (WORKFLOW.parents[2] / "independent-evaluator" / "github" / "ruleset-main.json").exists()
