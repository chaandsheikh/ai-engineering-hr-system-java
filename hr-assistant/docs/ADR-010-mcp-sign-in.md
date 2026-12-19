# ADR-010: How an MCP client signs in as the employee (Java)

**Status:** accepted, 19 Dec 2026 (prompt 7.1). **Context:** Phase 7 puts three read-only HR tools behind an MCP server.
Claude Code, Claude Desktop or ChatGPT must read Maya's leave **with Maya's own Horilla rights**. This is the Java twin of
the Python repo's ADR-010; the decision is the same, the code is not.

## Constraints

- MCP authorization (spec 2026-07-28): the server is an OAuth 2.1 resource server; tokens are made for it (RFC 8707);
  PKCE; it must not pass a client's token through to another service.
- Horilla has no OAuth server, only its web login and a JWT API. Its core, database, login and permissions must not
  change, and `horilla_db` is never written.
- No admin or service account for Horilla: Horilla checks every permission, as in every phase.

## Decision

A small OAuth authorization server **inside the MCP service** (`hr-mcp`, classes `OAuthServer` and `Bridge`), its state in
the **assistant's own database** (migration V6), and the consent step in **Horilla's bridge** after Horilla's normal login
(`horilla-hr/ai_assistant/mcp_views.py`, unchanged from the Python repo):

1. The client registers and opens `/authorize` (PKCE S256, `resource` = this server's `/mcp`). The request is kept 10
   minutes and the browser goes to Horilla's consent page.
2. Horilla's own `login_required`; the page shows the app, what it may read and where the answer goes. Maya clicks
   **Authorise access** (CSRF-protected, cannot be framed).
3. The bridge mints a 60-minute Horilla token **for `request.user` only** and posts it server to server, with the shared
   secret, to `hr-mcp`. `hr-mcp` asks Horilla who it is and issues a one-time code (5 minutes).
4. `/token` swaps code and PKCE verifier for **our** token: random, 55 minutes, made for `hr-mcp`'s `/mcp`, stored as a
   SHA-256 hash. Maya's Horilla token is stored AES-GCM encrypted next to it and used only by `hr-mcp` to call Horilla as her.
5. Revoke, Horilla logout (the bridge's logout signal) or expiry end access. No refresh token.

## Spring Authorization Server, or our own endpoints

**Our own endpoints** (about 300 lines in `OAuthServer` and `Bridge`). The authorization server is part of Spring Security
since 7.0; Spring Boot 4.2.1 manages 7.2.1, and its documentation (read 19 Dec 2026) describes the protocol endpoints, an
RFC 7591 registration endpoint (off by default, with an open mode), consent pages and JDBC services. It is a good library for
the usual case, where the authorization server itself shows a login page and signs people in. Here the person signs in at
**Horilla**, a different program, and the approval reaches `hr-mcp` as a server-to-server call. What would have been left to
write on top of the library is most of what we have now:

- a login step that is not a Spring Security login: a custom entry point to Horilla, and a way to turn the bridge's call into
  the `Authentication` the `/authorize` endpoint expects (the documentation page does not say how the end user is authenticated);
- the Horilla token has to travel with the authorization and be kept encrypted, and "end every sign-in of one employee" is
  a query of our own. Both mean our own tables or a customised `OAuth2AuthorizationService`, next to the library's;
- registration still needs its open mode and our limits, and the documentation page does not mention the `iss` answer
  parameter (RFC 9207) that the MCP rules ask for, so that would be ours to add too;
- Spring Security would join the classpath that `hr-assistant` shares, and its default filter chain would lock `/v1`, which
  phases 1 to 6 do not expect.

The checks the library would have made for free are written once, in `OAuthServer`, and tested: exact redirect match at
`/authorize` and `/token`, no redirect to an unknown client or address, S256 only, the code bound to its client and
verifier, `iss` on every answer including errors.

## Rejected

| Option | Why not |
|---|---|
| Pass the client's token to Horilla, or accept a Horilla JWT from the client | Token passthrough: forbidden by the MCP rules; the client would hold a Horilla credential |
| An admin or service account, filtering by employee id in our code | Horilla would no longer check permissions; one bug and Maya reads Ravi |
| The MCP server asks for Maya's password | Teaches people to type their HR password into a third-party page |
| An OAuth server inside Horilla (django-oauth-toolkit) | New tables and settings in `horilla_db` and Horilla's core |
| Keep a Horilla **refresh** token in `hr-mcp` | 30-day life; creating one writes to Horilla's `token_blacklist` tables |
| A bridge endpoint that mints a Horilla token whenever `hr-mcp` asks | A service account in disguise. Our bridge mints only at the person's own click |
| Keycloak in front of Horilla | A whole new service and a second login for three read-only tools |

## Where the Java server differs from the Python one

Behaviour kept; four weaknesses seen in the Python design are fixed:

- **A wrong PKCE verifier uses the code up** (Python: the code survived a wrong guess, RFC 9700 says it should not).
- **Registration is capped** (30 a minute, 1000 clients, a client is purged after 30 days without a sign-in); Python's
  `/register` was open and `mcp_client` was never cleaned. The cap can still be filled by a local process; the person's click
  stays the gate, and registration needs no secret by design.
- **A bad Horilla token does not burn the person's sign-in request** (Python used the request up before Horilla had said
  who was there).
- **Revoke and logout wipe the stored Horilla token** from the row at once (Python only marked the row revoked, so the
  encrypted token stayed until expiry). The tool name a client sends is cleaned before it reaches the audit table or the
  log (Python wrote it as sent).

## Consequences

- `ai_assistant_db` holds Horilla access tokens of people who clicked Authorise, encrypted, for at most 60 minutes. A leak
  of the database **and** the shared secret could read their leave until then. The encryption key comes from the shared
  secret, which also authenticates the bridge: one secret, two uses, with their own label.
- Horilla logout ends MCP access through our signal; a Horilla *access* token already handed over stays valid in Horilla
  until it expires (Horilla's own limitation), but `hr-mcp` forgets it at once.
- The consent page shows the app's name as the app registered it. We cut it to 80 plain characters; we cannot prove it. The
  address the answer goes back to is shown too, and it can only be loopback or on the allow list.
- Dynamic Client Registration is deprecated in the 2026-07-28 spec (still allowed). Client ID Metadata Documents are not
  offered.
