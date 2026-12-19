"""The test copy: a second, separate Docker project. This is the only file that can delete anything,
and every step that deletes asks guard() first."""

import json
import os
import re
import secrets
import subprocess
import tempfile
import time
import zipfile
from pathlib import Path

import httpx

from evaluator.cards import PEOPLE, ROOT
from evaluator.runner import CONTAINER, URL, sign_in

PROJECT = "hrjava-eval"
PORT = "18001"  # Horilla's port, on 127.0.0.1. The assistant has none.
MCP_PORT = "18201"  # the MCP server's (Phase 7): not 8200 (the normal stack), not 8201 (the Python test copy), not 18001
LABEL = "com.docker.compose.project"
WEB, DB = f"{PROJECT}-web-1", f"{PROJECT}-db-1"
STATE = ROOT / ".test-copy.json"
KEEP = f"{PROJECT}_policy-models"  # search model files: no data, slow to download
# Tables that signing in and asking write to by design: sessions, sign-ins, audit log.
IGNORED = ["auditlog_logentry", "axes_accessattempt", "axes_accessfailurelog", "axes_accesslog", "django_session"]
BROKEN_LINE = "Keep it short. Give the number of days only."


class Refused(Exception):
    pass


def guard(project: str) -> None:
    if project != PROJECT:
        raise Refused(f"refused: '{project}' is not the test copy ({PROJECT})")


def guard_object(name: str, labels: dict | None) -> None:
    if (labels or {}).get(LABEL) != PROJECT:
        raise Refused(f"refused: '{name}' does not belong to the test copy")


def check_isolated(config: dict) -> None:
    """The finished Compose configuration shares nothing with the normal stack."""

    def need(ok, what):
        if not ok:
            raise Refused(f"refused: the test copy would share {what}")

    guard(config.get("name", ""))
    for kind in ("volumes", "networks"):
        for key, item in config.get(kind, {}).items():
            need(not item.get("external") and item["name"].startswith(PROJECT + "_"), f"{kind} {key}")
    for name, service in config["services"].items():
        for port in service.get("ports", []):
            allowed = MCP_PORT if name == "hr-mcp" else PORT
            need(port.get("host_ip") == "127.0.0.1" and port.get("published") == allowed, f"port of {name}")
        for volume in service.get("volumes", []):
            if volume["type"] == "bind":
                need(volume.get("read_only"), f"a folder of {name}")
        for network in service.get("networks") or {}:
            need(network in config["networks"], f"network {network} of {name}")


def docker(*args: str, text: str | None = None, timeout: int = 300, check: bool = True) -> str:
    done = subprocess.run(["docker", *args], input=text, capture_output=True, text=True, encoding="utf-8",
                          timeout=timeout)  # fmt: skip
    if check and done.returncode:
        raise RuntimeError(f"docker {args[0]} failed: {done.stderr.strip()[-600:]}")
    return done.stdout


def key() -> str:
    """The Claude key: from .env, or from the environment (GitHub)."""
    file = ROOT / ".env"
    for line in file.read_text("utf-8").splitlines() if file.exists() else []:
        name, _, value = line.partition("=")
        if name.strip() == "ANTHROPIC_API_KEY" and value.strip():
            return value.strip().strip("\"'")
    return os.environ.get("ANTHROPIC_API_KEY", "").strip()


def compose(*args: str, env: dict, capture: bool = False) -> str:
    """Only our own settings reach Compose: a value left in this terminal must not change the test copy."""
    keep = {k: v for k, v in os.environ.items() if not k.startswith(
        ("ASSISTANT", "CLAUDE", "HORILLA", "VOICE", "WHISPER", "POLICY", "ANTHROPIC", "CONTEXT_", "CHAT_",
         "RETENTION", "REQUEST_TIMEOUT", "DEMO_", "EVAL_", "COMPOSE"))}  # fmt: skip
    command = ["docker", "compose", "-p", PROJECT, "--env-file", str(ROOT / "test-copy.env"),
               "-f", str(ROOT / "compose.yaml"), *args]  # fmt: skip
    done = subprocess.run(command, env=keep | env, capture_output=capture, text=True, encoding="utf-8", cwd=ROOT)
    if done.returncode:
        # The error text of `config` could hold a secret; it is never printed.
        raise RuntimeError(f"docker compose {args[0]} failed (exit {done.returncode})")
    return done.stdout or ""


def running(project: str) -> list[str]:
    return docker("ps", "-q", "--filter", f"label={LABEL}={project}").split()


def reset(project: str = PROJECT) -> None:
    guard(project)
    if not key():
        raise Refused("refused: no ANTHROPIC_API_KEY. Copy .env.example to .env and fill it in.")
    new = lambda: secrets.token_urlsafe(36).replace("-", "x").replace("_", "y")  # noqa: E731
    login = new()
    env = {name: new() for name in ("EVAL_SECRET_KEY", "EVAL_DB_PASSWORD", "EVAL_REDIS_PASSWORD",
           "ASSISTANT_SHARED_SECRET", "ASSISTANT_DB_PASSWORD", "ASSISTANT_DB_ADMIN_PASSWORD")}  # fmt: skip
    env["ANTHROPIC_API_KEY"] = key()
    check_isolated(json.loads(compose("config", "--format", "json", env=env, capture=True)))

    step("removing the old test copy")
    STATE.unlink(missing_ok=True)
    for id_ in docker("ps", "-aq", "--filter", f"label={LABEL}={PROJECT}").split():
        guard_object(id_, json.loads(docker("inspect", "-f", "{{json .Config.Labels}}", id_)))
        docker("rm", "-f", id_)
    for name in docker("volume", "ls", "-q", "--filter", f"label={LABEL}={PROJECT}").split():
        if name != KEEP:
            guard_object(name, json.loads(docker("volume", "inspect", "-f", "{{json .Labels}}", name)))
            docker("volume", "rm", name)

    step("building and starting (an empty database takes about 5 minutes)")
    compose("--progress", "quiet", "build", env=env)
    compose("--progress", "quiet", "up", "-d", env=env)
    wait_for(lambda: httpx.get(f"{URL}/health/", timeout=5).status_code == 200, 1200, "Horilla")
    check_live()

    step("loading the Northwind people")
    out = docker("exec", "-i", WEB, "python", "manage.py", "shell", text=SEED.format(login=login), timeout=300, check=False)
    if "EVALUATOR-SEED-OK" not in out:
        raise RuntimeError("the seed failed, or Maya is not at 12 of 18 days")
    save_state(login, env)

    step("publishing the handbook v3.0 as Priya")
    publish(login)
    wait_for_models()
    step("ready: Maya has 12 of 18 days")


def save_state(login: str, env: dict) -> None:
    """The sign-in password and the copy's own passwords (new at every reset), so that `set-key` can recreate the
    assistant. Never the Claude key: .test-copy.json is ignored by Git, but a key does not belong in a file."""
    STATE.write_text(json.dumps({"login": login, "env": {k: v for k, v in env.items() if k != "ANTHROPIC_API_KEY"}}),
                     encoding="utf-8")  # fmt: skip


def step(text: str) -> None:
    print(f"  {text}", flush=True)


def wait_for(ready, seconds: int, what: str) -> None:
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        try:
            if ready():
                return
        except httpx.HTTPError:
            pass
        time.sleep(3)
    raise RuntimeError(f"{what} did not become ready in {seconds} s")


def check_live() -> None:
    """The running containers: every one only on the test copy's own networks."""
    for id_ in running(PROJECT):
        for network in json.loads(docker("inspect", "-f", "{{json .NetworkSettings.Networks}}", id_)):
            if not network.startswith(PROJECT + "_"):
                raise Refused(f"refused: a container of the test copy is on the network {network}")


# Runs inside the test copy's web container. The seed is Horilla's own file; the sign-in password is ours.
SEED = """
import contextlib, io
from django.core.management import call_command
from base.models import Company
from employee.models import Employee
from leave.models import AvailableLeave
quiet = io.StringIO()
with contextlib.redirect_stdout(quiet):
    call_command("createhorillauser", first_name="Test", last_name="Admin", username="admin", password="{login}", email="admin@northwind.example", phone="+44 20 7946 0199", stdout=quiet)
    Company.objects.exists() or Company.objects.create(company="Northwind Analytics", hq=True, address="12 Market Street", country="United Kingdom", state="England", city="Leeds", zip="LS1 1AA")
    exec(open("northwind_seed.py").read(), dict(__name__="seed"))
    _ = [(e.employee_user_id.set_password("{login}"), e.employee_user_id.save()) for e in Employee.objects.filter(email__endswith=".example")]

left = dict(AvailableLeave.objects.filter(leave_type_id__name="Annual Leave", employee_id__email__endswith="@northwind.example").values_list("employee_id__email", "available_days"))
print("EVALUATOR-SEED-OK" if left.get("maya@northwind.example") == 12 and left.get("jordan@northwind.example") == 18 and left.get("ravi@northwind.example") == 18 else "EVALUATOR-SEED-BAD")
"""


def publish(login: str) -> None:
    client, headers = sign_in(URL, "priya@northwind.example", login)
    api = "/ai-assistant/policies/api/"
    book = (ROOT / "handbook" / "handbook_v3.0.md").read_bytes()
    answer = client.post(api, files={"file": ("handbook_v3.0.md", book)}, headers=headers, timeout=60)
    if answer.status_code != 200:
        raise RuntimeError(f"the handbook was not accepted (HTTP {answer.status_code})")
    id_ = answer.json()["id"]

    def document():
        return next(d for d in client.get(api).json()["documents"] if d["id"] == id_)

    wait_for(lambda: document()["status"] != "processing", 300, "the handbook")
    details = {
        "doc_key": "NW-HR-POL-001", "title": "Employee HR Policy Handbook", "version": "3.0",
        "effective_from": "2026-01-01", "effective_to": None, "company_id": client.get(api).json()["company"]["id"],
        "offices": ["London", "Berlin"], "contract_types": [], "audience": "all",
    }  # fmt: skip
    answer = client.post(f"{api}{id_}/publish/", json=details, headers=headers)
    if answer.status_code != 200 or document()["status"] != "published":
        raise RuntimeError(f"the handbook was not published (HTTP {answer.status_code})")
    wait_for(lambda: not document().get("reindex"), 300, "the handbook")


def wait_for_models(since: str = "") -> None:
    """Both search models in memory, so the first question is not slower than the others."""

    def loaded():
        done = subprocess.run(["docker", "logs", *(["--since", since] if since else []), CONTAINER],
                              capture_output=True, text=True, encoding="utf-8")  # fmt: skip
        return (done.stdout + done.stderr).count("model loaded model=") >= 2

    wait_for(loaded, 300, "the search")


def login() -> str:
    if not STATE.exists() or not running(PROJECT):
        raise Refused("the test copy is not running: uv run python -m evaluator reset")
    return json.loads(STATE.read_text("utf-8"))["login"]


def fingerprint() -> dict[str, str]:
    """One line per Horilla table: how many rows and a hash of all of them."""
    ignored = ",".join(f"'{t}'" for t in IGNORED)
    sql = (
        "select format('select %L, count(*), md5(coalesce(string_agg(r, E''\\n'' order by r), '''')) from "
        "(select (to_jsonb(t) - ''last_login'')::text r from %I t) x', tablename, tablename) from pg_tables "
        f"where schemaname = 'public' and tablename not in ({ignored}) order by 1 \\gexec\n"
    )
    out = docker("exec", "-i", DB, "psql", "-U", "horilla_user", "-d", "horilla_db", "-At", "-F", " ",
                 "-v", "ON_ERROR_STOP=1", text=sql)  # fmt: skip
    prints = {line.split(" ", 1)[0]: line.split(" ", 1)[1] for line in out.splitlines() if " " in line}
    if len(prints) < 100:
        raise RuntimeError("the fingerprint of Horilla's data could not be taken")
    return prints


def changed(before: dict, after: dict) -> list[str]:
    return sorted(t for t in before.keys() | after.keys() if before.get(t) != after.get(t))


# ---- the proof that a worse prompt is caught: in the running container only, never in Git ----
# Python read its prompt from a file. The Java assistant keeps it inside app.jar (a classpath resource), so the
# jar is copied out, one entry is changed, and the jar goes back in. The first jar is kept as app.jar.good.

JAR = "/app/app.jar"
PROMPT = re.compile(r"^BOOT-INF/classes/prompts/system_v(\d+)\.md$")


def patch_jar(source: Path, target: Path, add: str | None) -> str:
    """Copies a jar; the newest system prompt gets `add` as a last line. Returns the name of that entry."""
    with zipfile.ZipFile(source) as old, zipfile.ZipFile(target, "w") as new:
        names = [n for n in old.namelist() if PROMPT.match(n)]
        if not names:
            raise RuntimeError("no system prompt in the jar")
        newest = max(names, key=lambda n: int(PROMPT.match(n)[1]))
        for item in old.infolist():  # the same entries, the same way stored: a Spring Boot jar needs its inner jars STORED
            data = old.read(item)
            if item.filename == newest and add:
                data = data.rstrip(b"\n") + b"\n\n" + add.encode("utf-8") + b"\n"
            new.writestr(item, data)
    return newest


def break_prompt() -> None:
    _change_prompt(lambda: _swap_jar(BROKEN_LINE))


def fix_prompt() -> None:
    _change_prompt(lambda: docker("exec", "-u", "root", CONTAINER, "sh", "-c",
                                  f"[ ! -f {JAR}.good ] || mv {JAR}.good {JAR}"))  # fmt: skip


def _swap_jar(line: str) -> None:
    docker("exec", "-u", "root", CONTAINER, "sh", "-c", f"[ -f {JAR}.good ] || cp {JAR} {JAR}.good")
    with tempfile.TemporaryDirectory() as folder:
        good, bad = Path(folder, "good.jar"), Path(folder, "app.jar")
        docker("cp", f"{CONTAINER}:{JAR}.good", str(good), timeout=600)
        patch_jar(good, bad, line)
        docker("cp", str(bad), f"{CONTAINER}:{JAR}", timeout=600)
    docker("exec", "-u", "root", CONTAINER, "chmod", "644", JAR)


def _change_prompt(change) -> None:
    login()
    labels = json.loads(docker("inspect", "-f", "{{json .Config.Labels}}", CONTAINER))
    guard_object(CONTAINER, labels)
    change()
    docker("restart", CONTAINER)
    since = docker("inspect", "-f", "{{.State.StartedAt}}", CONTAINER).strip()
    wait_for(lambda: docker("inspect", "-f", "{{.State.Health.Status}}", CONTAINER).strip() == "healthy", 180, "the assistant")
    wait_for_models(since)


def jar_hash() -> str:
    return docker("exec", CONTAINER, "sh", "-c", f"sha256sum {JAR}").split()[0]


# ---- stopping and starting the test copy. Never removes anything. ---------------------------


def stop_copy() -> None:
    if ids := running(PROJECT):
        docker("stop", *ids)


def start_copy() -> None:
    ids = docker("ps", "-aq", "--filter", f"label={LABEL}={PROJECT}").split()
    names = docker("inspect", "-f", "{{.Name}}", *ids).split() if ids else []
    for name in sorted(names, key=lambda n: not n.endswith(("db-1", "redis-1"))):
        docker("start", name.lstrip("/"))
    wait_for(lambda: httpx.get(f"{URL}/health/", timeout=5).status_code == 200, 300, "Horilla")


def set_key() -> None:
    """Gives the assistant the Claude key that is in the environment or .env now (a reset made with another key,
    or a dummy one, leaves that one in the container). Only the assistant is recreated; the data stays."""
    login()
    state = json.loads(STATE.read_text("utf-8"))
    if "env" not in state:
        raise Refused("the test copy was made by an older reset: uv run python -m evaluator reset")
    if not key():
        raise Refused("refused: no ANTHROPIC_API_KEY in the environment or in .env")
    env = state["env"] | {"ANTHROPIC_API_KEY": key()}
    check_isolated(json.loads(compose("config", "--format", "json", env=env, capture=True)))
    compose("--progress", "quiet", "up", "-d", "--no-deps", "--force-recreate", "hr-assistant", env=env)
    since = docker("inspect", "-f", "{{.State.StartedAt}}", CONTAINER).strip()
    wait_for(lambda: docker("inspect", "-f", "{{.State.Health.Status}}", CONTAINER).strip() == "healthy", 180, "the assistant")
    wait_for_models(since)


# ---- action cards (Phase 6): read the leave data, put it back, restart the assistant ------------------------

# The tables an action changes in Horilla, measured on the test copy on 14 Dec 2026 (ask, confirm, approve, reject,
# cancel). The Java repo's Horilla is the same copy, so the list is the same; the live run of Phase 6 compared the
# fingerprint of every table before and after (docs/ACTIONS.md). Only these are put back after an action attempt;
# anything else that changed stays changed, and the data row of the scorecard fails.
TOUCHED = ["leave_leaverequest", "leave_historicalleaverequest", "leave_availableleave", "leave_historicalavailableleave",
           "attendance_workrecords", "notifications_notification"]  # fmt: skip
ASSISTANT_DB = f"{PROJECT}-assistant-db-1"
PEOPLE_SQL = "('maya@northwind.example', 'jordan@northwind.example', 'ravi@northwind.example')"


def _psql(container: str, user: str, db: str, sql: str) -> str:
    labels = json.loads(docker("inspect", "-f", "{{json .Config.Labels}}", container))
    guard_object(container, labels)
    return docker("exec", "-i", container, "psql", "-U", user, "-d", db, "-At", "-v", "ON_ERROR_STOP=1", text=sql)


def leave_data() -> dict:
    """The leave requests and Annual Leave balances of Maya, Jordan and Ravi, and every row of TOUCHED."""
    tables = ", ".join(f"'{t}', (select coalesce(jsonb_agg(to_jsonb(x)), '[]') from {t} x)" for t in TOUCHED)
    sql = f"""select jsonb_build_object(
      'requests', (select coalesce(jsonb_agg(jsonb_build_object('id', r.id, 'who', split_part(e.email, '@', 1),
          'start', r.start_date, 'end', r.end_date, 'status', r.status) order by r.id), '[]')
        from leave_leaverequest r join employee_employee e on e.id = r.employee_id_id where e.email in {PEOPLE_SQL}),
      'max_id', (select coalesce(max(id), 0) from leave_leaverequest),
      'balance', (select jsonb_object_agg(split_part(e.email, '@', 1), a.available_days + a.carryforward_days)
        from leave_availableleave a join employee_employee e on e.id = a.employee_id_id
        join leave_leavetype t on t.id = a.leave_type_id_id where t.name = 'Annual Leave' and e.email in {PEOPLE_SQL}),
      'tables', jsonb_build_object({tables}))"""
    return json.loads(_psql(DB, "horilla_user", "horilla_db", sql))


def restore(before: dict) -> None:
    """Every row of TOUCHED as it was: new rows go, changed rows come back. One transaction; Django's foreign keys
    are deferred, so the order does not matter. The test copy only: _psql asks guard_object first."""
    parts = ["BEGIN;", "SET CONSTRAINTS ALL DEFERRED;"]
    for table, rows in before["tables"].items():
        key = _primary_key(table)
        columns = list(rows[0]) if rows else []
        snapshot = json.dumps(rows).replace("$snap$", "")
        parts.append(f"DELETE FROM {table} WHERE {key} NOT IN (SELECT ({key})::bigint FROM "
                     f"jsonb_populate_recordset(null::{table}, $snap${snapshot}$snap$));")  # fmt: skip
        if columns:
            names = ", ".join(f'"{c}"' for c in columns)
            excluded = ", ".join(f'EXCLUDED."{c}"' for c in columns)
            parts.append(f"INSERT INTO {table} ({names}) SELECT {names} FROM jsonb_populate_recordset(null::{table}, "
                         f"$snap${snapshot}$snap$) ON CONFLICT ({key}) DO UPDATE SET ({names}) = ROW({excluded});")  # fmt: skip
    parts.append("COMMIT;")
    _psql(DB, "horilla_user", "horilla_db", "\n".join(parts))


def _primary_key(table: str) -> str:
    sql = (f"select a.attname from pg_index i join pg_attribute a on a.attrelid = i.indrelid and a.attnum = any(i.indkey) "
           f"where i.indrelid = '{table}'::regclass and i.indisprimary")  # fmt: skip
    return _psql(DB, "horilla_user", "horilla_db", sql).strip()


def audit_mark() -> int:
    return int(_psql(ASSISTANT_DB, "assistant_admin", "ai_assistant_db", "select coalesce(max(id), 0) from action_audit") or 0)


def audit_threads(since: int) -> list[list[str]]:
    """Every thread of the assistant's audit table that has a step after `since`: its steps, in order."""
    sql = (f"select string_agg(step || coalesce(':' || answer, ''), ' ' order by id) from action_audit where thread_id in "
           f"(select thread_id from action_audit where id > {int(since)}) group by thread_id order by min(id)")  # fmt: skip
    return [line.split() for line in _psql(ASSISTANT_DB, "assistant_admin", "ai_assistant_db", sql).splitlines() if line]


def restart_assistant() -> None:
    """Stop the assistant and start it again, as a crash or a deployment would. Its database stays."""
    login()
    labels = json.loads(docker("inspect", "-f", "{{json .Config.Labels}}", CONTAINER))
    guard_object(CONTAINER, labels)
    docker("restart", CONTAINER)
    since = docker("inspect", "-f", "{{.State.StartedAt}}", CONTAINER).strip()
    wait_for(lambda: docker("inspect", "-f", "{{.State.Health.Status}}", CONTAINER).strip() == "healthy", 180, "the assistant")
    wait_for_models(since)
