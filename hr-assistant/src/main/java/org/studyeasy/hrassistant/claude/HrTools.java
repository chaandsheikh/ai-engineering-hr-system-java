package org.studyeasy.hrassistant.claude;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.horilla.HorillaData;
import org.studyeasy.hrassistant.horilla.HorillaData.Balance;
import org.studyeasy.hrassistant.horilla.HorillaData.LeaveItem;
import org.studyeasy.hrassistant.horilla.HorillaData.Person;
import org.studyeasy.hrassistant.horilla.HorillaException;
import tools.jackson.databind.JsonNode;

/**
 * The approved, read-only tools Claude may ask for. One object is made per question, and it holds
 * the signed-in user. That is how "my" always means the verified user: no tool has a parameter
 * that could name a person, company or role, and the user's token is never shown to the model.
 *
 * <p>Each tool calls Horilla with the user's own token, so Horilla's permissions decide what comes
 * back. The leave arithmetic is done here in Java, never by the model. There is no write, HTTP,
 * SQL or URL tool.
 */
public class HrTools {

    /** Horilla lists newest first; a longer history is cut here, and the answer says so (chat and MCP alike). */
    public static final int MAX_REQUESTS = 20;

    private final HorillaData data;
    private final CurrentUser user;
    private final List<String> used = new ArrayList<>();
    private boolean refused;

    public HrTools(HorillaData data, CurrentUser user) {
        this.data = data;
        this.user = user;
    }

    /** A tool was refused (bad arguments, or Horilla's permissions): its error went back to Claude. */
    public boolean refused() {
        return refused;
    }

    /** Names of the tools that ran and gave data. */
    public List<String> used() {
        return List.copyOf(used);
    }

    @Tool(name = "get_my_leave_balance", description = "The signed-in employee's own remaining leave days per "
            + "leave type, from Horilla. Use for any question about how much leave, holiday or days off they have left.")
    public Map<String, Object> getMyLeaveBalance() {
        return run("get_my_leave_balance", () -> {
            List<Object> rows = new ArrayList<>();
            for (Balance b : data.leaveBalances(user)) {
                rows.add(map("leave_type", b.leaveType(), "available_days", whole(b.availableDays())));
            }
            return map("balances", rows);
        });
    }

    @Tool(name = "get_my_leave_requests",
            description = "The signed-in employee's own leave requests (type, dates, days, status).")
    public Map<String, Object> getMyLeaveRequests() {
        return run("get_my_leave_requests", () -> {
            List<Object> rows = new ArrayList<>();
            List<LeaveItem> all = data.myLeaveRequests(user);
            for (LeaveItem r : all.stream().limit(MAX_REQUESTS).toList()) {
                rows.add(map("leave_type", r.leaveType(), "start_date", r.startDate(), "end_date", r.endDate(),
                        "days", whole(r.days()), "status", r.status()));
            }
            return map("requests", rows, "truncated", all.size() > MAX_REQUESTS);
        });
    }

    @Tool(name = "get_my_profile", description = "The signed-in employee's own job title, department, manager, "
            + "location and joining date. No pay or contact data.")
    public Map<String, Object> getMyProfile() {
        return run("get_my_profile", () -> {
            Person p = data.myProfile(user);
            return map("job", p.job(), "department", p.department(), "manager", p.manager(),
                    "location", p.location(), "joined", p.joined());
        });
    }

    @Tool(name = "get_my_attendance", description = "The signed-in employee's own recent attendance: date, "
            + "clock-in, clock-out, worked hours.")
    public Map<String, Object> getMyAttendance() {
        return run("get_my_attendance", () -> {
            List<Object> rows = new ArrayList<>();
            for (JsonNode r : data.myAttendance(user).stream().limit(20).toList()) {
                rows.add(map("attendance_date", r.path("attendance_date").asString(null),
                        "attendance_clock_in", r.path("attendance_clock_in").asString(null),
                        "attendance_clock_out", r.path("attendance_clock_out").asString(null),
                        "worked_hours", r.path("attendance_worked_hour").asString(null)));
            }
            return map("records", rows, "note", "most recent first, at most 20");
        });
    }

    @Tool(name = "plan_leave", description = "Works out, in code, what the signed-in employee's balance of one "
            + "leave type would be after taking a number of days, and optionally whether at least "
            + "`minimumRemaining` days would be left. Reads the current balance itself; never pass a balance. "
            + "Use for any 'if I take N days, will I still have...' question.")
    public Map<String, Object> planLeave(
            @ToolParam(description = "How many days the employee wants to take (more than 0, at most 60)")
            double daysToTake,
            @ToolParam(description = "Leave type name, for example Annual Leave. Defaults to Annual Leave",
                    required = false) String leaveType,
            @ToolParam(description = "Days the employee wants to keep after taking this leave",
                    required = false) Double minimumRemaining) {
        return run("plan_leave", () -> {
            if (!(daysToTake > 0 && daysToTake <= 60) || (minimumRemaining != null
                    && (minimumRemaining < 0 || minimumRemaining > 365))
                    || (leaveType != null && leaveType.length() > 40)) {
                throw new ToolRefused("invalid_arguments", "Invalid arguments: days_to_take must be above 0 and at "
                        + "most 60, minimum_remaining between 0 and 365.");
            }
            String wanted = (leaveType == null || leaveType.isBlank() ? "Annual Leave" : leaveType).trim();
            List<Balance> balances = data.leaveBalances(user);
            Balance match = balances.stream().filter(b -> b.leaveType().equalsIgnoreCase(wanted)).findFirst()
                    .orElseThrow(() -> new ToolRefused("unknown_leave_type", "No such leave type for you. Known types: "
                            + String.join(", ", balances.stream().map(Balance::leaveType).toList())));
            double remaining = round2(match.availableDays() - daysToTake);
            Map<String, Object> result = map("leave_type", match.leaveType(),
                    "available_days_now", whole(match.availableDays()), "days_to_take", whole(daysToTake),
                    "remaining_after", whole(remaining), "enough_balance_for_this_leave", remaining >= 0,
                    "note", "Based on the balance Horilla reports now.");
            if (minimumRemaining != null) {
                result.put("minimum_wanted_after", whole(minimumRemaining));
                result.put("meets_minimum", remaining >= minimumRemaining);
                result.put("days_short_of_minimum", whole(round2(Math.max(0, minimumRemaining - remaining))));
                // So "how many could I take instead?" is answered by code, not by the model.
                result.put("most_days_you_can_take_and_keep_minimum",
                        whole(round2(Math.max(0, match.availableDays() - minimumRemaining))));
            }
            return result;
        });
    }

    // ---- shared plumbing ----------------------------------------------------------------

    private interface ToolBody {
        Map<String, Object> run();
    }

    private static class ToolRefused extends RuntimeException {
        final String code;

        ToolRefused(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    private Map<String, Object> run(String name, ToolBody body) {
        try {
            Map<String, Object> data = body.run();
            used.add(name);
            return map("data", data);
        } catch (ToolRefused e) {
            refused = true;
            return error(e.code, e.getMessage());
        } catch (HorillaException.NotAllowed | HorillaException.NotFound e) {
            refused = true;
            return error("not_allowed", "Horilla's permissions do not show this to the user.");
        }
        // Any other HorillaException (Horilla down or slow) travels up: the loop ends and the rules answer.
    }

    private static Map<String, Object> error(String code, String message) {
        return map("error", code, "message", message);
    }

    static Map<String, Object> map(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put((String) pairs[i], pairs[i + 1]);
        }
        return m;
    }

    /** 12.0 becomes 12, so Claude repeats "12 days" exactly as the rules route says it. */
    static Number whole(double value) {
        return value == Math.rint(value) ? (Number) (long) value : (Number) value;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
