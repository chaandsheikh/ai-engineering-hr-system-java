package org.studyeasy.hrmcp;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.claude.HrTools;
import org.studyeasy.hrassistant.horilla.HorillaData;
import org.studyeasy.hrassistant.horilla.HorillaException;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.McpSchema.CallToolOutcome;
import io.modelcontextprotocol.modern.McpSchema.CallToolRequest;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.modern.server.feature.McpSyncToolRepository;
import io.modelcontextprotocol.modern.server.feature.ToolsPage;
import tools.jackson.databind.json.JsonMapper;

/**
 * The three MCP tools: a thin adapter over the ONE tool layer, {@link HrTools}, which the chat uses too, so both paths
 * return the same data. Neither takes an argument: "my" is always the person who signed in, read from our own verified
 * token, never from what the client sends. On every call: a per-person rate limit, an input size limit and strict
 * arguments (anything at all, such as employee_id, is refused before Horilla is asked), then the shared layer runs with
 * the person's own Horilla token and a deadline, and one audit line is written: who, which tool, when, the outcome.
 * No message text, no arguments, no token. Errors are one short sentence.
 *
 * <p>The descriptions are read by the model, so they are reviewed like code: what the tool returns, nothing it should do.
 */
public class McpTools implements McpSyncToolRepository {

    static final String INSTRUCTIONS = "Read-only Horilla HR tools for the employee who signed in. They show that person's "
            + "own profile, leave balance and leave requests and nothing about anyone else. They cannot request, approve, "
            + "cancel or change leave: leave requests are made in the AI assistant panel inside Horilla, where a confirm "
            + "card asks first.";

    static final Map<String, Object> NO_INPUT = props("type", "object", "properties", Map.of(), "additionalProperties", false);

    private record Def(String description, Map<String, Object> output, Function<HrTools, Map<String, Object>> shared) {}

    /** MCP name to its description, output schema and the method of the shared layer. */
    static final Map<String, Def> TOOLS = new LinkedHashMap<>();

    static {
        TOOLS.put("get_leave_balance", new Def("Remaining leave days per leave type for the signed-in employee, as Horilla "
                + "reports them. Takes no input. Read-only.",
                object(props("balances", array(object(props("leave_type", Map.of("type", "string"),
                        "available_days", Map.of("type", "number")), "leave_type", "available_days"))), "balances"),
                HrTools::getMyLeaveBalance));
        TOOLS.put("list_my_requests", new Def("The signed-in employee's own leave requests: leave type, start and end date, "
                + "days and status, newest first, at most 20. Takes no input. Read-only: it cannot create, change or cancel "
                + "a request.",
                object(props("requests", array(object(props("leave_type", Map.of("type", "string"),
                        "start_date", Map.of("type", "string"), "end_date", Map.of("type", "string"),
                        "days", Map.of("type", "number"), "status", Map.of("type", "string")),
                        "leave_type", "start_date", "end_date", "days", "status")),
                        "truncated", Map.of("type", "boolean")), "requests", "truncated"),
                HrTools::getMyLeaveRequests));
        Map<String, Object> text = Map.of("type", List.of("string", "null"));
        TOOLS.put("get_my_profile", new Def("The signed-in employee's own job title, department, manager, work location and "
                + "joining date, as Horilla shows them. No name, pay, bank or contact data. Takes no input. Read-only.",
                object(props("job", text, "department", text, "manager", text, "location", text, "joined", text),
                        "job", "department", "manager", "location", "joined"),
                HrTools::getMyProfile));
    }

    private static Map<String, Object> object(Map<String, Object> properties, String... required) {
        // The order of the properties and of "required" is the one written here: tests pin the whole schema.
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "object");
        m.put("properties", properties);
        if (required.length > 0) {
            m.put("required", List.of(required));
        }
        return m;
    }

    private static Map<String, Object> array(Map<String, Object> items) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "array");
        m.put("items", items);
        return m;
    }

    /** Properties in the order they are written, like the Python server's schemas. */
    private static Map<String, Object> props(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put((String) pairs[i], pairs[i + 1]);
        }
        return m;
    }

    static final Map<String, String> MESSAGES = Map.ofEntries(
            Map.entry("not_signed_in", "Please sign in again."),
            Map.entry("unknown_tool", "There is no such tool. Only get_my_profile, get_leave_balance and list_my_requests exist."),
            Map.entry("too_large", "The input is too large."),
            Map.entry("invalid_arguments", "These tools take no input; they always read your own data."),
            Map.entry("identity_not_allowed", "These tools take no person, id or role; they read your own data."),
            Map.entry("rate_limited", "Too many calls in a minute. Please wait a moment."),
            Map.entry("timeout", "Horilla took too long to answer. Please try again."),
            Map.entry("not_allowed", "Horilla's permissions do not show this to you."),
            Map.entry("unavailable", "Horilla cannot be reached right now."),
            Map.entry("error", "Something went wrong reading Horilla."));

    /** Argument names that would choose whose data is read. Refused with their own message, whatever the tool. */
    static final Set<String> IDENTITY_KEYS = Set.of("employee", "employee_id", "employee_name", "user", "user_id", "username",
            "email", "name", "person", "company", "company_id", "role", "manager", "token", "as_user", "on_behalf_of");

    private static final Logger log = LoggerFactory.getLogger("org.studyeasy.hrmcp.audit");

    private final McpProperties props;
    private final McpStore store;
    private final HorillaData data;
    private final JsonMapper json;
    private final Clock clock;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<Integer, java.util.ArrayDeque<Long>> recent = new java.util.HashMap<>();

    public McpTools(McpProperties props, McpStore store, HorillaData data, JsonMapper json, Clock clock) {
        this.props = props;
        this.store = store;
        this.data = data;
        this.json = json;
        this.clock = clock;
    }

    // The repository the MCP server asks ------------------------------------------------------------------------------

    private static Tool tool(String name, Def def, Map<String, Object> input) {
        McpSchema.ToolAnnotations readOnly = McpSchema.ToolAnnotations.builder().readOnlyHint(true).destructiveHint(false)
                .idempotentHint(true).openWorldHint(false).build();
        return Tool.builder(name, input).description(def.description()).outputSchema(def.output()).annotations(readOnly).build();
    }

    /** What tools/list shows: the strict schema, no input at all. */
    static List<Tool> toolList() {
        List<Tool> out = new ArrayList<>();
        TOOLS.forEach((name, def) -> out.add(tool(name, def, NO_INPUT)));
        return out;
    }

    @Override
    public ToolsPage list(McpRequestContext ctx, String cursor) {
        return ToolsPage.of(toolList());
    }

    /**
     * Any name finds a tool: the three real ones, and for every other name one that only answers "there is no such tool".
     * So a client that asks for request_leave gets an ordinary error result, and the call is audited like the others.
     */
    @Override
    public McpSyncTool find(McpRequestContext ctx, String name) {
        // The SDK would check the arguments against the strict schema itself, before our code: it would answer with its own
        // long message, and the call would leave no audit line. So the definition used to RUN a call accepts any object;
        // the call itself refuses everything but {} (run(), "invalid_arguments"), and tools/list still shows the strict one.
        Def def = TOOLS.get(name);
        Tool definition = def != null ? tool(name, def, Map.of("type", "object")) : Tool.builder(name, Map.of("type", "object")).build();
        return McpSyncTool.of(definition, (c, request) -> McpSyncResponse.<CallToolOutcome>result(
                call((McpSession) c.transportContext().get(McpGate.SESSION), request)));
    }

    // One call ---------------------------------------------------------------------------------------------------------

    static class Refused extends Exception {
        final String code;

        Refused(String code) {
            super(code, null, false, false);
            this.code = code;
        }
    }

    CallToolResult call(McpSession session, CallToolRequest request) {
        long started = System.nanoTime();
        String outcome = "ok";
        try {
            Map<String, Object> result = run(session, request.name(), request.arguments());
            return CallToolResult.builder().addContent(McpSchema.TextContent.builder(json.writeValueAsString(result)).build())
                    .structuredContent(result).build();
        } catch (Refused e) {
            outcome = e.code;
            return CallToolResult.builder().addContent(McpSchema.TextContent.builder(MESSAGES.get(e.code)).build())
                    .isError(true).build();
        } finally {
            audit(session, request.name(), outcome, (int) ((System.nanoTime() - started) / 1_000_000));
        }
    }

    private Map<String, Object> run(McpSession session, String name, Map<String, Object> arguments) throws Refused {
        if (session == null) {
            throw new Refused("not_signed_in");
        }
        Def def = name == null ? null : TOOLS.get(name);
        if (def == null) {
            throw new Refused("unknown_tool");
        }
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        if (json.writeValueAsString(args).length() > props.maxInputBytes()) {
            throw new Refused("too_large");
        }
        if (!allow(session.employeeId())) {
            throw new Refused("rate_limited");
        }
        if (!args.isEmpty()) {
            boolean forged = args.keySet().stream().anyMatch(k -> IDENTITY_KEYS.contains(k.toLowerCase(Locale.ROOT)));
            throw new Refused(forged ? "identity_not_allowed" : "invalid_arguments");
        }
        CurrentUser user = new CurrentUser(session.employeeId(), session.name(), session.role(), Map.of(), session.horillaToken());
        Future<Map<String, Object>> work = workers.submit(() -> def.shared().apply(new HrTools(data, user)));
        try {
            Map<String, Object> answer = work.get((long) (props.toolTimeoutSeconds() * 1000), TimeUnit.MILLISECONDS);
            if (answer.containsKey("error")) {
                throw new Refused("not_allowed".equals(answer.get("error")) ? "not_allowed" : "error");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> shown = (Map<String, Object>) answer.get("data");
            return shown;
        } catch (TimeoutException e) {
            work.cancel(true);
            throw new Refused("timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Refused("error");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof HorillaException.NotSignedIn) {
                throw new Refused("not_signed_in");
            }
            if (cause instanceof HorillaException.NotAllowed || cause instanceof HorillaException.NotFound) {
                throw new Refused("not_allowed");
            }
            if (cause instanceof HorillaException.Unavailable) {
                throw new Refused("unavailable");
            }
            // Logged by type only: no trace, no data, no token.
            log.warn("mcp tool failed tool={} error={}", clean(name), cause.getClass().getSimpleName());
            throw new Refused("error");
        }
    }

    /** At most N calls per person in any 60 seconds (in this process). */
    private synchronized boolean allow(int employeeId) {
        long now = clock.millis();
        java.util.ArrayDeque<Long> seen = recent.computeIfAbsent(employeeId, k -> new java.util.ArrayDeque<>());
        while (!seen.isEmpty() && now - seen.peekFirst() >= 60_000) {
            seen.pollFirst();
        }
        if (seen.size() >= props.callsPerMinute()) {
            return false;
        }
        seen.addLast(now);
        return true;
    }

    /** A tool name comes from the client: only plain characters reach the audit and the log. */
    static String clean(String name) {
        String plain = name == null ? "?" : name.replaceAll("[^A-Za-z0-9_.-]", "?");
        return plain.length() > 64 ? plain.substring(0, 64) : plain;
    }

    private void audit(McpSession session, String name, String outcome, int ms) {
        McpStore.AuditLine line = new McpStore.AuditLine(clock.instant(), session == null ? null : session.employeeId(),
                session == null ? null : session.name(), session == null ? null : session.clientId(), clean(name), outcome, ms);
        log.info("mcp call {} ms={}", line.text(), ms);
        try {
            store.addAudit(line);
        } catch (RuntimeException e) {  // the answer is not lost because the audit table is down
            log.warn("mcp audit not saved: {}", e.getClass().getSimpleName());
        }
    }
}
