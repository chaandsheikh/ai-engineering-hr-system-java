"""What changed when the test copy was pointed at the Java assistant."""

import json
import re
import zipfile

import pytest

from evaluator import runner, testcopy
from evaluator.testcopy import Refused, check_isolated, guard, patch_jar

# Everything else on this PC that the test copy must never be mistaken for.
OTHERS = ["horilla-hr", "hr-assistant", "hr-assistant-java", "horilla-eval", "hrjava-live-horilla", "hrjava-live-asst",
          "hrjava-eval-horilla", "hrjava-eval-asst", "hrjava-eval2"]


@pytest.mark.parametrize("project", OTHERS)
def test_the_test_copy_is_not_any_other_project(project):
    with pytest.raises(Refused):
        guard(project)
    with pytest.raises(Refused):
        testcopy.guard_object("x", {"com.docker.compose.project": project})


@pytest.mark.parametrize("port", ["8000", "8001", "8100", "8200", "8201", "18101", "18201"])
def test_only_port_18001_is_accepted(port):
    config = {"name": testcopy.PROJECT, "services": {"web": {"ports": [{"host_ip": "127.0.0.1", "published": port}]}},
              "volumes": {}, "networks": {}}  # fmt: skip
    with pytest.raises(Refused):
        check_isolated(config)


def test_the_port_in_the_compose_file_is_the_port_the_evaluator_asks_on():
    horilla = (testcopy.ROOT / "compose.horilla.yaml").read_text("utf-8")
    assert f"127.0.0.1:{testcopy.PORT}:8000" in horilla and runner.URL == f"http://localhost:{testcopy.PORT}"
    assert re.search(rf"^name: {testcopy.PROJECT}$", (testcopy.ROOT / "compose.yaml").read_text("utf-8"), re.M)


def test_no_command_can_stop_or_start_the_normal_stack():
    text = (testcopy.ROOT / "evaluator" / "testcopy.py").read_text("utf-8")
    main = (testcopy.ROOT / "evaluator" / "__main__.py").read_text("utf-8")
    for gone in ("stop_normal", "start_normal", "need_alone", "stop-normal", "start-normal"):
        assert gone not in text and gone not in main


def test_the_key_comes_from_the_environment_or_from_dot_env(tmp_path, monkeypatch):
    monkeypatch.setattr(testcopy, "ROOT", tmp_path)
    monkeypatch.delenv("ANTHROPIC_API_KEY", raising=False)
    assert testcopy.key() == ""
    monkeypatch.setenv("ANTHROPIC_API_KEY", " sk-from-environment ")
    assert testcopy.key() == "sk-from-environment"
    (tmp_path / ".env").write_text('ANTHROPIC_API_KEY="sk-from-file"\n', encoding="utf-8")
    assert testcopy.key() == "sk-from-file"


def test_the_key_goes_to_docker_only_through_the_environment(monkeypatch):
    seen = {}

    def fake(command, **kwargs):
        seen.update(command=command, env=kwargs["env"])

        class Done:
            returncode, stdout = 0, ""

        return Done()

    monkeypatch.setattr(testcopy.subprocess, "run", fake)
    monkeypatch.setenv("CLAUDE_MODEL", "something-left-in-this-terminal")
    testcopy.compose("up", "-d", env={"ANTHROPIC_API_KEY": "sk-secret-value", "EVAL_DB_PASSWORD": "x"})
    assert "sk-secret-value" not in " ".join(seen["command"])
    assert seen["env"]["ANTHROPIC_API_KEY"] == "sk-secret-value" and "CLAUDE_MODEL" not in seen["env"]


def test_a_failed_compose_command_never_prints_what_it_said(monkeypatch):
    class Done:
        returncode, stdout, stderr = 1, "", "interpolated sk-secret-value"

    monkeypatch.setattr(testcopy.subprocess, "run", lambda *a, **k: Done())
    with pytest.raises(RuntimeError) as error:
        testcopy.compose("config", env={"ANTHROPIC_API_KEY": "sk-secret-value"})
    assert "sk-secret-value" not in str(error.value)


def test_the_saved_state_has_the_passwords_of_the_copy_but_never_the_key(tmp_path, monkeypatch):
    monkeypatch.setattr(testcopy, "STATE", tmp_path / ".test-copy.json")
    testcopy.save_state("sign-in", {"EVAL_DB_PASSWORD": "p1", "ANTHROPIC_API_KEY": "sk-secret-value"})
    text = (tmp_path / ".test-copy.json").read_text("utf-8")
    assert "sk-secret-value" not in text and json.loads(text)["env"] == {"EVAL_DB_PASSWORD": "p1"}


def test_set_key_refuses_when_the_copy_is_not_running(monkeypatch):
    monkeypatch.setattr(testcopy, "running", lambda project: [])
    monkeypatch.setattr(testcopy.subprocess, "run", lambda *a, **k: pytest.fail("docker was called"))
    with pytest.raises(Refused):
        testcopy.set_key()


def make_jar(path):
    with zipfile.ZipFile(path, "w") as jar:
        jar.writestr(zipfile.ZipInfo("BOOT-INF/lib/inner.jar"), b"PK-inner", compress_type=zipfile.ZIP_STORED)
        jar.writestr("BOOT-INF/classes/prompts/system_v3.md", "old prompt\n")
        jar.writestr("BOOT-INF/classes/prompts/system_v10.md", "the newest prompt\n")
        jar.writestr("BOOT-INF/classes/prompts/notes_v1.md", "notes prompt\n")


def test_the_broken_prompt_is_added_to_the_newest_prompt_only(tmp_path):
    make_jar(tmp_path / "a.jar")
    entry = patch_jar(tmp_path / "a.jar", tmp_path / "b.jar", testcopy.BROKEN_LINE)
    assert entry == "BOOT-INF/classes/prompts/system_v10.md"
    with zipfile.ZipFile(tmp_path / "b.jar") as new, zipfile.ZipFile(tmp_path / "a.jar") as old:
        assert new.read(entry).decode().endswith("the newest prompt\n\n" + testcopy.BROKEN_LINE + "\n")
        for name in old.namelist():
            if name != entry:
                assert new.read(name) == old.read(name)
        assert new.getinfo("BOOT-INF/lib/inner.jar").compress_type == zipfile.ZIP_STORED
        assert new.namelist() == old.namelist()


def test_a_jar_without_a_system_prompt_is_refused(tmp_path):
    with zipfile.ZipFile(tmp_path / "a.jar", "w") as jar:
        jar.writestr("x.txt", "x")
    with pytest.raises(RuntimeError):
        patch_jar(tmp_path / "a.jar", tmp_path / "b.jar", "x")


def test_the_mcp_server_of_the_test_copy_has_a_port_that_meets_no_other_stack():
    assert testcopy.MCP_PORT == "18201"
    assert testcopy.MCP_PORT not in {"8200", "8201", testcopy.PORT, "8100", "8000", "8001"}
    from evaluator import mcp

    assert mcp.MCP_URL == f"http://localhost:{testcopy.MCP_PORT}"
    assistant = (testcopy.ROOT / "compose.assistant.yaml").read_text("utf-8")
    assert f"127.0.0.1:{testcopy.MCP_PORT}:8200" in assistant and "hrjava-eval-app" in assistant
    assert f"http://localhost:{testcopy.MCP_PORT}/mcp" in (testcopy.ROOT / "compose.horilla.yaml").read_text("utf-8")
    assert f"HORILLA_PUBLIC_URL: http://localhost:{testcopy.PORT}" in assistant
