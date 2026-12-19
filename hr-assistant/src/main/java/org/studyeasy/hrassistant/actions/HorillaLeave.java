package org.studyeasy.hrassistant.actions;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.studyeasy.hrassistant.horilla.HorillaClient;
import org.studyeasy.hrassistant.horilla.HorillaClient.Written;
import org.studyeasy.hrassistant.horilla.HorillaException;
import tools.jackson.databind.JsonNode;

/**
 * Every Horilla call the actions make, and the only writes in hr-assistant. Fixed paths, whole numbers and dates
 * only, always with the token of the person acting: Horilla checks each one.
 *
 * <pre>
 *   POST   /api/v1/leave/user-request/        ask for leave (Horilla adds the employee itself)
 *   DELETE /api/v1/leave/user-request/{id}/   withdraw one's own request while it is waiting
 *   PUT    /api/v1/leave/approve/{id}/        the manager approves (never the requester)
 *   PUT    /api/v1/leave/reject/{id}/         the manager rejects
 * </pre>
 */
@Component
public class HorillaLeave {

    static final String USER_REQUESTS = "/api/v1/leave/user-request/";

    public record Balance(int leaveTypeId, String leaveType, double days) {}

    public record LeaveRequest(int id, Integer employeeId, String employee, int leaveTypeId, String leaveType,
                               LocalDate start, LocalDate end, double days, String status) {

        /** What a manager's yes is bound to: if any of this changes, the card no longer holds. */
        public Map<String, Object> details() {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("request_id", id);
            d.put("employee_id", employeeId);
            d.put("leave_type_id", leaveTypeId);
            d.put("start_date", start.toString());
            d.put("end_date", end.toString());
            d.put("days", ActionRules.daysText(days));
            return d;
        }
    }

    /** What Horilla answered to a write. */
    public record Result(int status, JsonNode body) {}

    private final HorillaClient horilla;

    public HorillaLeave(HorillaClient horilla) {
        this.horilla = horilla;
    }

    public int whoami(String token) {
        return horilla.get("/api/v1/mobile/home/", token).path("employee").path("id").asInt();
    }

    public List<Balance> balances(String token) {
        List<Balance> out = new ArrayList<>();
        for (JsonNode r : horilla.getAll("/api/v1/leave/available-leave/", token)) {
            out.add(new Balance(r.path("leave_type_id").path("id").asInt(), r.path("leave_type_id").path("name").asString(),
                    r.path("available_days").asDouble() + r.path("carryforward_days").asDouble(0)));
        }
        return out;
    }

    public List<LeaveRequest> myRequests(String token) {
        return horilla.getAll(USER_REQUESTS, token).stream().map(HorillaLeave::request).toList();
    }

    /** The description of one of the user's own requests (the list leaves it out). */
    public String myRequestNote(String token, int requestId) {
        return horilla.get(USER_REQUESTS + requestId + "/", token).path("description").asString("");
    }

    /** Requests waiting for a decision that Horilla lets this user oversee (403 for staff). */
    public List<LeaveRequest> teamWaiting(String token) {
        return horilla.getAll("/api/v1/leave/request/", token, 2).stream()
                .filter(r -> "requested".equals(r.path("status").asString()))
                .map(HorillaLeave::request).toList();
    }

    /** The status of one request this manager may see, decided or not; null if Horilla says no. */
    public String teamRequestStatus(String token, int requestId) {
        try {
            JsonNode data = horilla.get("/api/v1/leave/request/" + requestId + "/", token);
            return data.isObject() ? data.path("status").asString() : null;
        } catch (HorillaException.NotAllowed | HorillaException.NotFound e) {
            return null;
        }
    }

    public Result create(String token, Map<String, Object> args, String key) {
        String reason = String.valueOf(args.getOrDefault("reason", "")).strip();
        String note = (reason.isEmpty() ? "" : reason + " ") + "(AI assistant ref " + key + ")";
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("leave_type_id", args.get("leave_type_id"));
        body.put("start_date", args.get("start_date"));
        body.put("end_date", args.get("end_date"));
        body.put("description", note);
        return result(horilla.write("POST", USER_REQUESTS, token, body));
    }

    public Result withdraw(String token, int requestId) {
        return result(horilla.write("DELETE", USER_REQUESTS + requestId + "/", token, null));
    }

    public Result decide(String token, int requestId, boolean approve) {
        return result(horilla.write("PUT", "/api/v1/leave/" + (approve ? "approve" : "reject") + "/" + requestId + "/",
                token, null));
    }

    private static Result result(Written written) {
        return new Result(written.status(), written.body());
    }

    static LeaveRequest request(JsonNode r) {
        JsonNode person = r.path("employee_id").isObject() ? r.path("employee_id") : null;
        return new LeaveRequest(r.path("id").asInt(), person != null && person.has("id") ? person.path("id").asInt() : null,
                person == null ? null : person.path("full_name").asString(null),
                r.path("leave_type_id").path("id").asInt(), r.path("leave_type_id").path("name").asString(),
                LocalDate.parse(r.path("start_date").asString()), LocalDate.parse(r.path("end_date").asString()),
                r.path("requested_days").asDouble(), r.path("status").asString());
    }
}
