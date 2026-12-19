package org.studyeasy.hrmcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/** The door of /mcp, the limits on every call, and a real MCP client library (the Java SDK's own) using the server. */
@TestPropertySource(properties = {"mcp.calls-per-minute=3", "mcp.max-input-bytes=64"})
class McpGateTest extends McpTest {

    @Test
    void the_java_mcp_client_lists_the_three_tools_and_reads_12_days() {
        String token = signIn("maya-token");
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder(RESOURCE)
                .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers, context) ->
                        headers.set("Authorization", "Bearer " + token))).build();
        McpSyncClient client = McpClient.sync(transport).clientInfo(new McpSchema.Implementation("test-client", null, "1", null, null, null)).build();
        List<String> names = new ArrayList<>();
        client.tools().list().tools().forEach(t -> names.add(t.name()));
        assertThat(names).containsExactly("get_leave_balance", "list_my_requests", "get_my_profile");
        McpSchema.CallToolResult balance = client.tool("get_leave_balance").call();
        assertThat(balance.isError()).isNotEqualTo(true);
        assertThat(JSON.writeValueAsString(balance.structuredContent())).contains("\"Annual Leave\"", "\"available_days\":12");
    }

    @org.junit.jupiter.api.BeforeEach
    void kim() {
        PEOPLE.add("kim-token", new McpPeople.Person(31, "Kim Wells", "employee", McpPeople.balances("Annual Leave", 5.0),
                org.studyeasy.hrassistant.support.Data.page(), null));
    }

    @Test
    void the_rate_limit_is_per_person_and_input_size_is_checked_first() {
        String ravi = signIn("ravi-token");
        String kim = signIn("kim-token");
        List<Boolean> mine = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            mine.add(result(call(ravi, "get_leave_balance", Map.of())).path("isError").asBoolean(false));
        }
        assertThat(mine).containsExactly(false, false, false, true);
        assertThat(result(call(ravi, "get_leave_balance", Map.of())).path("content").get(0).path("text").asString())
                .containsIgnoringCase("too many");
        assertThat(result(call(kim, "get_leave_balance", Map.of())).path("isError").asBoolean(false)).isFalse();  // per person
        assertThat(audit()).contains("Ravi Patel / get_leave_balance / rate_limited");
    }

    @Test
    void input_over_the_limit_is_too_large_and_never_reaches_horilla() {
        String token = signIn("jordan-token");
        long before = PEOPLE.leaveReads();
        JsonNode result = result(call(token, "get_leave_balance", Map.of("q", "x".repeat(200))));
        assertThat(result.path("content").get(0).path("text").asString()).isEqualTo("The input is too large.");
        assertThat(PEOPLE.leaveReads()).isEqualTo(before);
        assertThat(audit()).contains("Jordan Lee / get_leave_balance / too_large");
    }

    List<String> audit() {
        return jdbc.queryForList("select user_name, tool, outcome from mcp_audit order by id").stream()
                .map(r -> r.get("USER_NAME") + " / " + r.get("TOOL") + " / " + r.get("OUTCOME")).toList();
    }

    @Test
    void a_body_over_64_KiB_is_refused_declared_or_chunked() {
        String token = signIn("jordan-token");
        String big = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"pad\":\"" + "x".repeat(70_000) + "\"}";
        HttpRequest.Builder declared = HttpRequest.newBuilder(URI.create(RESOURCE)).header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(big));
        assertThat(send(declared).status()).isEqualTo(413);
        InputStream stream = new ByteArrayInputStream(big.getBytes(StandardCharsets.UTF_8));
        HttpRequest.Builder chunked = HttpRequest.newBuilder(URI.create(RESOURCE)).header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofInputStream(() -> stream));
        assertThat(send(chunked).status()).isEqualTo(413);
    }

    @Test
    void a_browser_page_on_another_origin_cannot_call_the_server() {
        String token = signIn("jordan-token");
        HttpRequest.Builder evil = HttpRequest.newBuilder(URI.create(RESOURCE)).header("Authorization", "Bearer " + token)
                .header("Origin", "http://evil.example").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}"));
        assertThat(send(evil).status()).isEqualTo(403);
    }

    @Test
    void a_wrong_host_name_is_refused_against_dns_rebinding() throws Exception {
        String token = signIn("jordan-token");
        String body = "{}";
        try (Socket socket = new Socket("127.0.0.1", PORT)) {
            socket.getOutputStream().write(("POST /mcp HTTP/1.1\r\nHost: evil.example\r\nAuthorization: Bearer " + token
                    + "\r\nContent-Type: application/json\r\nContent-Length: " + body.length() + "\r\nConnection: close\r\n\r\n" + body)
                    .getBytes(StandardCharsets.UTF_8));
            String answer = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(answer).startsWith("HTTP/1.1 4").doesNotContain("200 OK");  // Tomcat answers 421 itself, the MCP transport 403
        }
    }

    @Test
    void the_hosts_the_server_expects_are_accepted_by_name() throws Exception {
        String token = signIn("jordan-token");
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{\"_meta\":{"
                + "\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\",\"io.modelcontextprotocol/clientInfo\":"
                + "{\"name\":\"t\",\"version\":\"1\"},\"io.modelcontextprotocol/clientCapabilities\":{}}}}";
        for (String host : List.of("localhost:" + PORT, "hr-mcp:" + PORT, "127.0.0.1:" + PORT)) {
            try (Socket socket = new Socket("127.0.0.1", PORT)) {
                socket.getOutputStream().write(("POST /mcp HTTP/1.1\r\nHost: " + host + "\r\nAuthorization: Bearer " + token
                        + "\r\nContent-Type: application/json\r\nAccept: application/json, text/event-stream\r\n"
                        + "MCP-Protocol-Version: 2026-07-28\r\nMcp-Method: tools/list\r\nContent-Length: " + body.length()
                        + "\r\nConnection: close\r\n\r\n" + body).getBytes(StandardCharsets.UTF_8));
                assertThat(new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8)).as(host).startsWith("HTTP/1.1 200");
            }
        }
    }

    @Test
    void the_assistants_own_port_serves_no_mcp() {
        assertThat(send(HttpRequest.newBuilder(URI.create(BASE + "/mcp")).GET()).status()).isEqualTo(401);  // the gate, then POST only
    }
}
