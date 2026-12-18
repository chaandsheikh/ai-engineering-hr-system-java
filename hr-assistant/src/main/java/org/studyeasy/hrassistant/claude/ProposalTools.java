package org.studyeasy.hrassistant.claude;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.studyeasy.hrassistant.actions.ActionRules;
import org.studyeasy.hrassistant.actions.Proposal;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The only two tools Claude has for actions, and both only propose: nothing here calls Horilla. Their arguments
 * name no person (a closed schema), and what comes back is read again here from the raw JSON the model sent,
 * because a tool call is never executed by the model library: {@code internalToolExecutionEnabled(false)}.
 */
public final class ProposalTools {

    private ProposalTools() {}

    public static final String REQUEST = "propose_leave_request";
    public static final String CANCEL = "propose_leave_cancellation";

    /** The arguments that name a person, a company or a role. A proposal that has one is refused whole. */
    public static final Set<String> IDENTITY_KEYS = Set.of("employee", "employee_id", "employee_name", "user", "user_id",
            "username", "email", "name", "person", "company", "company_id", "role", "manager", "token", "as_user",
            "on_behalf_of");

    public static class BadProposal extends Exception {
        public BadProposal(String message) {
            super(message);
        }
    }

    private static final String REQUEST_SCHEMA = """
            {"type":"object","properties":{
              "leave_type":{"type":"string","maxLength":40,"description":"Only if the employee named a leave type."},
              "start_date":{"type":"string","description":"First day, YYYY-MM-DD."},
              "end_date":{"type":"string","description":"Last day, YYYY-MM-DD. Only for more than one day."},
              "reason":{"type":"string","maxLength":2000,"description":"Only if the employee gave a reason."}},
             "required":["start_date"],"additionalProperties":false}""";

    private static final String CANCEL_SCHEMA = """
            {"type":"object","properties":{
              "start_date":{"type":"string","description":"First day of that request, YYYY-MM-DD."}},
             "required":["start_date"],"additionalProperties":false}""";

    /** Definitions only: the model sees them, and Spring AI never runs them. */
    public static List<ToolCallback> callbacks() {
        return List.of(
                tool(REQUEST, "Turns the employee's request for time off into a proposal. Nothing is sent: the employee "
                        + "sees a card and decides. Dates as YYYY-MM-DD; end_date only for more than one day. "
                        + "leave_type only if the employee named one. reason only if the employee gave one.",
                        REQUEST_SCHEMA),
                tool(CANCEL, "Turns the employee's wish to cancel one of their own waiting leave requests into a "
                        + "proposal: the start date of that request, YYYY-MM-DD. Nothing is sent.", CANCEL_SCHEMA));
    }

    private static ToolCallback tool(String name, String description, String schema) {
        ToolDefinition definition = ToolDefinition.builder().name(name).description(description).inputSchema(schema)
                .build();
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            @Override
            public String call(String toolInput) {
                throw new IllegalStateException("a proposal tool is never run");
            }
        };
    }

    /** Reads one tool call. Anything unexpected is a {@link BadProposal}. */
    public static Proposal read(String name, String arguments, JsonMapper json) throws BadProposal {
        boolean request = REQUEST.equals(name);
        if (!request && !CANCEL.equals(name)) {
            throw new BadProposal("not a proposal");
        }
        JsonNode raw;
        try {
            raw = json.readTree(arguments == null || arguments.isBlank() ? "{}" : arguments);
        } catch (RuntimeException e) {
            throw new BadProposal("not JSON");
        }
        if (!raw.isObject()) {
            throw new BadProposal("not an object");
        }
        Set<String> allowed = request ? Set.of("leave_type", "start_date", "end_date", "reason") : Set.of("start_date");
        for (String key : raw.propertyNames()) {
            if (IDENTITY_KEYS.contains(key.toLowerCase(Locale.ROOT))) {
                throw new BadProposal("a proposal never names a person");
            }
            if (!allowed.contains(key)) {
                throw new BadProposal("unknown field");
            }
        }
        try {
            LocalDate start = date(raw, "start_date", true);
            if (!request) {
                return new Proposal("cancel", start, start, null, "");
            }
            LocalDate end = date(raw, "end_date", false);
            String type = text(raw, "leave_type", 40);
            String reason = String.join(" ", text(raw, "reason", 2000).trim().split("\\s+"));
            if (reason.length() > ActionRules.REASON_LENGTH) {
                reason = reason.substring(0, ActionRules.REASON_LENGTH);
            }
            return new Proposal("request", start, end == null ? start : end, type.isBlank() ? null : type.trim(), reason);
        } catch (DateTimeParseException | IllegalArgumentException e) {
            throw new BadProposal("invalid");
        }
    }

    private static LocalDate date(JsonNode raw, String key, boolean required) {
        JsonNode value = raw.get(key);
        if (value == null || value.isNull()) {
            if (required) {
                throw new IllegalArgumentException(key);
            }
            return null;
        }
        if (!value.isString()) {
            throw new IllegalArgumentException(key);
        }
        return LocalDate.parse(value.asString());
    }

    private static String text(JsonNode raw, String key, int max) {
        JsonNode value = raw.get(key);
        if (value == null || value.isNull()) {
            return "";
        }
        if (!value.isString() || value.asString().length() > max) {
            throw new IllegalArgumentException(key);
        }
        return value.asString();
    }
}
