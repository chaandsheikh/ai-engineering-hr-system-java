"""Phase 7, live: a real MCP client library (the Python `mcp` package) and a scripted browser (Playwright, Edge) against
a real Horilla and the Java hr-mcp. Prints one line per check. Nothing here is real data: the Northwind people."""

import asyncio
import json
import re
import subprocess
import sys
from urllib.parse import parse_qs, urlparse

import httpx
from mcp import Client
from mcp.client.auth import OAuthClientProvider
from mcp.shared.auth import AuthorizationCodeResult, OAuthClientMetadata
from playwright.async_api import async_playwright

HORILLA = "http://localhost:18040"
MCP = "http://localhost:18240"
RESOURCE = MCP + "/mcp"
PASSWORD = "Northwind@2026"  # the seed's local test password (docs/northwind-accounts.md)
RESULTS: list[tuple[str, bool, str]] = []


def check(name, ok, detail=""):
    RESULTS.append((name, bool(ok), detail))
    print(f"{'PASS' if ok else 'FAIL'}  {name}  {detail}", flush=True)


class Memory:
    """In-memory token storage, the way a client keeps its sign-in."""

    def __init__(self):
        self.tokens = None
        self.info = None

    async def get_tokens(self):
        return self.tokens

    async def set_tokens(self, tokens):
        self.tokens = tokens

    async def get_client_info(self):
        return self.info

    async def set_client_info(self, info):
        self.info = info


class Person:
    """One person's own browser (a Playwright context) and one MCP client signed in through it."""

    def __init__(self, browser, email, port):
        self.browser, self.email, self.port = browser, email, port
        self.callback = f"http://localhost:{port}/callback"
        self.context = None
        self.storage = Memory()
        self.pending = None
        self.sign_ins = 0
        self.consent_page = ""
        self.clicks = []

    async def redirect_handler(self, url):
        self.sign_ins += 1
        if self.sign_ins > 1 and self.email.startswith("blocked"):
            raise RuntimeError("no second sign-in wanted")
        self.context = self.context or await self.browser.new_context()
        page = await self.context.new_page()
        captured = {}

        async def catch(route):
            captured["url"] = route.request.url
            await route.fulfill(status=200, body="signed in")

        await page.route(f"http://localhost:{self.port}/**", catch)
        await page.goto(url)
        if "/login" in page.url:
            await page.fill("input[name=username]", self.email)
            await page.fill("input[name=password]", PASSWORD)
            await page.click("button[type=submit]")
            await page.wait_for_load_state("networkidle")
        # Horilla's consent page: the app, the person, where the answer goes, then the click.
        await page.wait_for_selector("button.allow", timeout=20000)
        self.consent_page = await page.inner_text("main")
        await page.click("button.allow")
        for _ in range(100):
            if "url" in captured:
                break
            await asyncio.sleep(0.1)
        await page.close()
        self.pending = captured["url"]

    async def callback_handler(self):
        q = parse_qs(urlparse(self.pending).query)
        return AuthorizationCodeResult(code=q["code"][0], state=q.get("state", [None])[0], iss=q.get("iss", [None])[0])

    def client(self):
        meta = OAuthClientMetadata(client_name="Claude Code (live check)", redirect_uris=[self.callback],
                                   token_endpoint_auth_method="none", grant_types=["authorization_code"])
        auth = OAuthClientProvider(RESOURCE, meta, self.storage, self.redirect_handler, self.callback_handler)
        return Client(RESOURCE, auth=auth)


def horilla_leave_requests(email):
    sql = ("select count(*) from leave_leaverequest r join employee_employee e on e.id = r.employee_id_id "
           f"where e.email = '{email}'")
    out = subprocess.run(["docker", "exec", "hrjava-p07-horilla-db-1", "psql", "-U", "horilla_user", "-d", "horilla_db",
                          "-At", "-c", sql], capture_output=True, text=True)
    return out.stdout.strip() or out.stderr.strip()[:200]


async def main():
    # 1. 401 and discovery -------------------------------------------------------------------------------------------
    async with httpx.AsyncClient() as web:
        first = await web.post(RESOURCE, json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
        header = first.headers.get("www-authenticate", "")
        found = re.search(r'resource_metadata="([^"]+)"', header)
        check("1a unknown client gets 401 with the resource metadata address", first.status_code == 401 and found, header)
        meta = (await web.get(found[1])).json()
        server = (await web.get(meta["authorization_servers"][0] + "/.well-known/oauth-authorization-server")).json()
        check("1b discovery: resource, issuer, S256 only, iss supported",
              meta["resource"] == RESOURCE and server["code_challenge_methods_supported"] == ["S256"]
              and server["authorization_response_iss_parameter_supported"], json.dumps(meta))

    async with async_playwright() as pw:
        browser = await pw.chromium.launch(channel="msedge", headless=True)
        maya = Person(browser, "maya@northwind.example", 33418)
        ravi = Person(browser, "ravi@northwind.example", 33419)
        before = horilla_leave_requests("maya@northwind.example")

        # 2. Maya: registration, sign-in, Authorise, three tools, 12 days -------------------------------------------
        async with maya.client() as client:
            tools = await client.list_tools()
            names = [t.name for t in tools.tools]
            check("2a the real client registered, signed in and lists three tools",
                  names == ["get_leave_balance", "list_my_requests", "get_my_profile"] and maya.sign_ins == 1, str(names))
            page = maya.consent_page
            check("2b Horilla's page named the app, the person and where the answer goes",
                  "Claude Code (live check)" in page and "localhost:33418" in page and "Authorise access" in page,
                  page.replace("\n", " | ")[:200])
            ro = [t.annotations.read_only_hint for t in tools.tools]
            check("2c every tool is annotated read-only", all(ro), str(ro))
            balance = await client.call_tool("get_leave_balance", {})
            text = json.dumps(balance.structured_content)
            annual = next(b for b in balance.structured_content["balances"] if b["leave_type"] == "Annual Leave")
            check("2d Maya reads 12 days of Annual Leave", annual["available_days"] == 12 and not balance.is_error, text)
            profile = await client.call_tool("get_my_profile", {})
            check("2e Maya's profile has job, department, manager, location, joined and no name or pay",
                  set(profile.structured_content) == {"job", "department", "manager", "location", "joined"}
                  and "Collins" not in json.dumps(profile.structured_content), json.dumps(profile.structured_content))
            requests = await client.call_tool("list_my_requests", {})
            check("2f list_my_requests answers with the cap flag", "truncated" in requests.structured_content,
                  json.dumps(requests.structured_content)[:200])
            maya_token = maya.storage.tokens.access_token
            check("2g the client holds OUR token, not Horilla's (no JWT, no refresh token)",
                  maya_token.count(".") == 0 and maya.storage.tokens.refresh_token is None, f"{len(maya_token)} chars")

            # 3. Ravi, a second client in another browser ----------------------------------------------------------------
            async with ravi.client() as other:
                got = await other.call_tool("get_leave_balance", {})
                annual = next(b for b in got.structured_content["balances"] if b["leave_type"] == "Annual Leave")
                check("3 a second client as Ravi reads 18 (and never Maya's 12)",
                      annual["available_days"] == 18 and "Ravi" not in ravi.consent_page.split("Signed in as")[0],
                      json.dumps(got.structured_content))
                ravi_token = ravi.storage.tokens.access_token
                forged = await other.call_tool("get_leave_balance", {"employee_id": 25})
                check("3b Ravi asking for Maya's data by id is refused", forged.is_error is True,
                      forged.content[0].text)

            # 4. A write is impossible: no tool exists ---------------------------------------------------------------
            result = await client.call_tool("request_leave", {"days": 2, "start_date": "2027-01-11"})
            check("4 asking for a write: error, no such tool, nothing changed in Horilla",
                  result.is_error and horilla_leave_requests("maya@northwind.example") == before,
                  f"{result.content[0].text} | requests {before} -> {horilla_leave_requests('maya@northwind.example')}")

        # 5. Maya's token works nowhere else ----------------------------------------------------------------------------
        async with httpx.AsyncClient() as web:
            meta = {"io.modelcontextprotocol/protocolVersion": "2026-07-28", "io.modelcontextprotocol/clientCapabilities": {},
                    "io.modelcontextprotocol/clientInfo": {"name": "live-check", "version": "1"}}
            body = {"jsonrpc": "2.0", "id": 1, "method": "tools/list", "params": {"_meta": meta}}
            horilla_api = await web.get(HORILLA + "/api/v1/mobile/home/", headers={"Authorization": f"Bearer {maya_token}"})
            check("5a our token is useless at Horilla's own API", horilla_api.status_code in (401, 403), str(horilla_api.status_code))
            bridge = await web.post(MCP + "/oauth/bridge/logout", json={"horilla_token": maya_token},
                                    headers={"X-Assistant-Secret": maya_token})
            check("5b our token is not the bridge secret", bridge.status_code == 401, str(bridge.status_code))
            other_host = await web.post(MCP + "/mcp", json=body, headers={"Authorization": "Bearer " + maya_token[:-2] + "xx"})
            check("5c a changed token is refused", other_host.status_code == 401, str(other_host.status_code))
            ok = await web.post(RESOURCE, json=body, headers={"Authorization": f"Bearer {maya_token}",
                                "MCP-Protocol-Version": "2026-07-28", "Mcp-Method": "tools/list",
                                "Accept": "application/json, text/event-stream"})
            check("5d (control) the same token still works at hr-mcp", ok.status_code == 200, str(ok.status_code))

            # 6. Maya logs out of Horilla: her client gets 401 ---------------------------------------------------------
            page = await maya.context.new_page()
            await page.goto(HORILLA + "/logout/")
            await page.wait_for_load_state("networkidle")
            await page.close()
            await asyncio.sleep(1)
            after = await web.post(RESOURCE, json=body, headers={"Authorization": f"Bearer {maya_token}",
                                   "MCP-Protocol-Version": "2026-07-28", "Mcp-Method": "tools/list",
                                   "Accept": "application/json, text/event-stream"})
            still = await web.post(RESOURCE, json=body, headers={"Authorization": f"Bearer {ravi_token}",
                                   "MCP-Protocol-Version": "2026-07-28", "Mcp-Method": "tools/list",
                                   "Accept": "application/json, text/event-stream"})
            check("6 after Maya logs out of Horilla her client gets 401; Ravi's is untouched",
                  after.status_code == 401 and still.status_code == 200, f"{after.status_code} / {still.status_code}")
        async with httpx.AsyncClient() as web:
            legacy = await web.post(RESOURCE, headers={"Authorization": f"Bearer {ravi_token}",
                                    "Accept": "application/json, text/event-stream", "MCP-Protocol-Version": "2025-11-25"},
                                    json={"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {
                                        "protocolVersion": "2025-11-25", "capabilities": {},
                                        "clientInfo": {"name": "legacy-check", "version": "1"}}})
            print(f"INFO  7 a client that only speaks 2025-11-25 and sends initialize: HTTP {legacy.status_code} {legacy.text[:200]}")
            old_list = await web.post(RESOURCE, headers={"Authorization": f"Bearer {ravi_token}",
                                      "Accept": "application/json, text/event-stream", "MCP-Protocol-Version": "2025-11-25"},
                                      json={"jsonrpc": "2.0", "id": 2, "method": "tools/list"})
            print(f"INFO  7b the same client asking tools/list without initialize: HTTP {old_list.status_code} {old_list.text[:200]}")
        # The real client, asked again, must go back to sign-in (it would open a browser): count that, do not follow it.
        maya.email = "blocked-" + maya.email
        try:
            async with maya.client() as again:
                await again.list_tools()
            check("6b the real client does not read again without a new sign-in", False, "it did")
        except BaseException as exc:  # noqa: BLE001
            check("6b the real client does not read again without a new sign-in", maya.sign_ins >= 2,
                  f"asked to sign in again ({type(exc).__name__})")
        await browser.close()

    bad = [r for r in RESULTS if not r[1]]
    print(f"\n{len(RESULTS) - len(bad)} of {len(RESULTS)} checks passed")
    sys.exit(1 if bad else 0)


asyncio.run(main())
