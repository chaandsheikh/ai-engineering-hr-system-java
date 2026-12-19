package org.studyeasy.hrassistant.support;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.studyeasy.hrassistant.support.FakeHorilla.Reply;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Just enough of Horilla's leave API, with a memory, behaving as the live probe of 14 Dec 2026 showed (docs/ACTIONS.md,
 * section 3). Horilla decides who may do what, as the real one does: approve and reject only by the requester's manager
 * and never by the requester; delete only one's own request while it is still waiting; overlapping dates refused.
 * People are told apart by their token: maya-token, jordan-token, ravi-token.
 */
public class LeaveHorilla implements FakeHorilla.Responder {

    public static final int MAYA = 25;
    public static final int JORDAN = 24;
    public static final int RAVI = 26;
    private static final Map<String, Integer> BY_TOKEN = Map.of("maya-token", MAYA, "jordan-token", JORDAN, "ravi-token", RAVI);
    private static final Map<Integer, String> NAMES = Map.of(MAYA, "Maya Collins", JORDAN, "Jordan Lee", RAVI, "Ravi Patel");
    private static final Map<Integer, String> TYPES = Map.of(8, "Annual Leave", 9, "Sick Leave");
    private static final Pattern ID = Pattern.compile("/(\\d+)/$");

    /** One request in Horilla. */
    public static final class Req {
        public int id;
        public int employee;
        public int type;
        public LocalDate start;
        public LocalDate end;
        public double days;
        public String status = "requested";
        public String description = "";
    }

    private final JsonMapper json = JsonMapper.builder().build();
    public final Map<Integer, Map<Integer, Double>> balance = new LinkedHashMap<>();
    public final Map<Integer, Req> requests = new LinkedHashMap<>();
    public final Map<Integer, Integer> manager = new LinkedHashMap<>();
    /** Every write that reached Horilla, as "who METHOD path". */
    public final List<String> writes = new CopyOnWriteArrayList<>();
    /** Horilla stores the next request, but the answer never arrives. */
    public volatile boolean lostAnswer;
    /** Horilla decides the next request, but the answer never arrives. */
    public volatile boolean lostDecision;
    private int nextId = 100;

    public LeaveHorilla() {
        reset();
    }

    public synchronized void reset() {
        balance.clear();
        balance.put(MAYA, balances(12.0));
        balance.put(JORDAN, balances(18.0));
        balance.put(RAVI, balances(18.0));
        requests.clear();
        manager.clear();
        manager.put(MAYA, JORDAN);
        manager.put(JORDAN, 27);
        manager.put(RAVI, 31);
        writes.clear();
        lostAnswer = false;
        lostDecision = false;
        nextId = 100;
    }

    private static Map<Integer, Double> balances(double annual) {
        Map<Integer, Double> out = new LinkedHashMap<>(); // in this order: Annual Leave, then Sick Leave
        out.put(8, annual);
        out.put(9, 10.0);
        return out;
    }

    public synchronized List<Req> requestsOf(int employee) {
        return requests.values().stream().filter(r -> r.employee == employee).toList();
    }

    public synchronized List<String> writesTo(String method) {
        return writes.stream().filter(w -> w.contains(" " + method + " ")).toList();
    }

    public synchronized double balanceOf(int employee, int type) {
        return balance.get(employee).get(type);
    }

    @Override
    public synchronized Reply respond(String method, String path, String authorization, String body) {
        Integer me = authorization == null ? null : BY_TOKEN.get(authorization.replace("Bearer ", ""));
        if (me == null) {
            return null;
        }
        String who = authorization.replace("Bearer ", "").replace("-token", "");
        if (!method.equals("GET")) {
            writes.add(who + " " + method + " " + path);
        }
        Matcher id = ID.matcher(path);
        Integer pk = id.find() ? Integer.valueOf(id.group(1)) : null;
        String route = path.replaceAll("\\d+/$", "<pk>/");
        List<Req> mine = requests.values().stream().filter(r -> r.employee == me).toList();
        List<Req> team = requests.values().stream().filter(r -> manager.get(r.employee) != null
                && manager.get(r.employee) == me).toList();
        switch (method + " " + route) {
            case "GET /api/v1/mobile/home/": {
                String role = !team.isEmpty() || me == JORDAN ? "manager" : "employee";
                return ok("{\"employee\":{\"id\":" + me + ",\"name\":\"" + NAMES.get(me) + "\"},\"capabilities\":{\"role\":\""
                        + role + "\",\"permissions\":{}}}");
            }
            case "GET /api/v1/employee/list/employees/":
                return ok(Data.page(NAMES.entrySet().stream().filter(e -> e.getKey() == me || manager.get(e.getKey()) == me)
                        .map(e -> "{\"id\":" + e.getKey() + ",\"employee_first_name\":\"" + e.getValue().split(" ")[0]
                                + "\",\"employee_last_name\":\"" + e.getValue().split(" ")[1] + "\"}").toArray(String[]::new)));
            case "GET /api/v1/employee/employee-work-information/":
                return ok(Data.page("{\"employee_id\":" + me + ",\"job_position_name\":\"Analyst\"}"));
            case "GET /api/v1/leave/available-leave/": {
                List<String> rows = new ArrayList<>();
                balance.get(me).forEach((type, days) -> rows.add("{\"id\":" + (me * 10 + type) + ",\"leave_type_id\":{\"id\":"
                        + type + ",\"name\":\"" + TYPES.get(type) + "\"},\"available_days\":" + days
                        + ",\"carryforward_days\":0.0}"));
                return ok(Data.page(rows.toArray(String[]::new)));
            }
            case "GET /api/v1/leave/user-request/":
                return ok(Data.page(mine.stream().map(r -> listed(r, false)).toArray(String[]::new)));
            case "GET /api/v1/leave/user-request/<pk>/": {
                Req r = requests.get(pk);
                if (r == null || r.employee != me) {
                    return bad("[\"LeaveRequest matching query does not exist.\"]");
                }
                return ok(listed(r, false).replaceFirst("}$", ",\"description\":" + quote(r.description) + "}"));
            }
            case "POST /api/v1/leave/user-request/":
                return create(me, body);
            case "DELETE /api/v1/leave/user-request/<pk>/": {
                Req r = requests.get(pk);
                if (r == null || r.employee != me) {
                    return bad("[\"LeaveRequest matching query does not exist.\"]");
                }
                if (!r.status.equals("requested")) {
                    return bad("{\"error\":\"Access Denied..\"}");
                }
                requests.remove(pk);
                return ok("{\"message\":\"Leave request deleted successfully..\"}");
            }
            case "GET /api/v1/leave/request/":
                if (team.isEmpty()) {
                    return new Reply(403, "{\"detail\":\"no\"}", 0, "application/json");
                }
                return ok(Data.page(team.stream().map(r -> listed(r, true)).toArray(String[]::new)));
            case "PUT /api/v1/leave/approve/<pk>/":
            case "PUT /api/v1/leave/reject/<pk>/": {
                Req r = requests.get(pk);
                if (r == null) {
                    return new Reply(403, "{\"error\":\"no permission\"}", 0, "application/json");
                }
                if (r.employee == me) {
                    return new Reply(403, "{\"error\":\"You cannot approve or reject your own request.\"}", 0, "application/json");
                }
                if (manager.get(r.employee) == null || manager.get(r.employee) != me) {
                    return new Reply(403, "{\"error\":\"no permission\"}", 0, "application/json");
                }
                if (!r.status.equals("requested")) {
                    return bad("[\"Nothing to approve.\"]");
                }
                boolean approve = path.contains("/approve/");
                if (approve) {
                    balance.get(r.employee).merge(r.type, -r.days, Double::sum);
                }
                r.status = approve ? "approved" : "rejected";
                if (lostDecision) {
                    lostDecision = false;
                    return FakeHorilla.LOST;
                }
                return ok("{}");
            }
            case "GET /api/v1/leave/request/<pk>/": {
                Req r = requests.get(pk);
                if (r == null || manager.get(r.employee) == null || manager.get(r.employee) != me) {
                    return new Reply(403, "{\"detail\":\"no\"}", 0, "application/json");
                }
                return ok(listed(r, true));
            }
            default:
                return null;
        }
    }

    private Reply create(int me, String body) {
        JsonNode in = json.readTree(body);
        LocalDate start = LocalDate.parse(in.path("start_date").asString());
        LocalDate end = LocalDate.parse(in.path("end_date").asString());
        for (Req r : requests.values()) {
            if (r.employee == me && !r.status.equals("cancelled") && !r.status.equals("rejected")
                    && !r.start.isAfter(end) && !r.end.isBefore(start)) {
                return bad("{\"non_field_errors\":[\"There is already a leave request for this date range.\"]}");
            }
        }
        double days = 0;
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
                days++;
            }
        }
        int type = in.path("leave_type_id").asInt();
        if (days > balance.get(me).get(type)) {
            return bad("{\"non_field_errors\":[\"Employee doesn't have enough leave days..\"]}");
        }
        Req r = new Req();
        r.id = ++nextId;
        r.employee = me;
        r.type = type;
        r.start = start;
        r.end = end;
        r.days = days;
        r.description = in.path("description").asString("");
        requests.put(r.id, r);
        if (lostAnswer) {
            lostAnswer = false;
            return FakeHorilla.LOST;
        }
        return new Reply(201, listed(r, false), 0, "application/json");
    }

    private String listed(Req r, boolean withEmployee) {
        String row = "{\"id\":" + r.id + ",\"leave_type_id\":{\"id\":" + r.type + ",\"name\":\"" + TYPES.get(r.type)
                + "\"},\"start_date\":\"" + r.start + "\",\"end_date\":\"" + r.end + "\",\"requested_days\":" + r.days
                + ",\"status\":\"" + r.status + "\"";
        if (withEmployee) {
            row += ",\"employee_id\":{\"id\":" + r.employee + ",\"full_name\":\"" + NAMES.get(r.employee) + "\"}";
        }
        return row + "}";
    }

    private String quote(String text) {
        return json.writeValueAsString(text);
    }

    private static Reply ok(String body) {
        return new Reply(200, body, 0, "application/json");
    }

    private static Reply bad(String body) {
        return new Reply(400, body, 0, "application/json");
    }
}
