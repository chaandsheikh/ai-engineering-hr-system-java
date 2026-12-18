package org.studyeasy.hrassistant.horilla;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.studyeasy.hrassistant.auth.CurrentUser;
import tools.jackson.databind.JsonNode;

/**
 * The allowlisted, read-only Horilla calls. Each one takes the verified user and nothing
 * else that could choose whose data is read: Horilla's own permissions decide what comes back.
 * Only the fields an answer needs are kept: no salary, email, phone, bank or payroll data.
 */
@Component
public class HorillaData {

    public record Balance(String leaveType, double availableDays) {}

    public record LeaveItem(String employee, String leaveType, String startDate, String endDate,
                            double days, String status) {}

    public record Person(int employeeId, String name, String job, String department, String manager,
                         String location, String joined) {}

    private final HorillaClient horilla;

    public HorillaData(HorillaClient horilla) {
        this.horilla = horilla;
    }

    public List<Balance> leaveBalances(CurrentUser user) {
        List<Balance> out = new ArrayList<>();
        for (JsonNode r : horilla.getAll("/api/v1/leave/available-leave/", user.token())) {
            out.add(new Balance(r.path("leave_type_id").path("name").asString(), r.path("available_days").asDouble()));
        }
        return out;
    }

    public List<LeaveItem> myLeaveRequests(CurrentUser user) {
        List<LeaveItem> out = new ArrayList<>();
        for (JsonNode r : horilla.getAll("/api/v1/leave/user-request/", user.token())) {
            out.add(leaveItem(r, null));
        }
        return out;
    }

    /** Requests Horilla lets this user oversee (403 for ordinary employees). */
    public List<LeaveItem> teamLeaveRequests(CurrentUser user) {
        List<LeaveItem> out = new ArrayList<>();
        for (JsonNode r : horilla.getAll("/api/v1/leave/request/", user.token())) {
            out.add(leaveItem(r, r.path("employee_id").path("full_name").asString()));
        }
        return out;
    }

    /** Work records Horilla shows this user: self for employees, team for managers, all for HR. */
    public List<Person> visiblePeople(CurrentUser user) {
        Map<Integer, String> names = names(user);
        List<Person> out = new ArrayList<>();
        for (JsonNode r : horilla.getAll("/api/v1/employee/employee-work-information/", user.token())) {
            int id = r.path("employee_id").asInt();
            out.add(new Person(id, names.getOrDefault(id, "Unknown"), text(r, "job_position_name"),
                    text(r, "department_name"), full(text(r, "reporting_manager_first_name"),
                            text(r, "reporting_manager_last_name")),
                    text(r, "location"), text(r, "date_joining")));
        }
        return out;
    }

    public Person myProfile(CurrentUser user) {
        for (Person person : visiblePeople(user)) {
            if (person.employeeId() == user.employeeId()) {
                return person;
            }
        }
        throw new HorillaException.NotAllowed("Horilla shows no work record for you.");
    }

    /**
     * A colleague the user may see, matched by name inside Horilla's scoped work records.
     * Returns null when no visible record matches, which covers "not allowed" too.
     */
    public Person findColleague(CurrentUser user, String name) {
        String wanted = name.toLowerCase();
        for (Person person : visiblePeople(user)) {
            if (person.employeeId() == user.employeeId()) {
                continue;
            }
            String full = person.name().toLowerCase();
            if (List.of(full.split("\\s+")).contains(wanted) || wanted.equals(full)) {
                return person;
            }
        }
        return null;
    }

    /** Names Horilla lists to this user. Used only to recognise a name in a question. */
    public List<String> directoryNames(CurrentUser user) {
        return new ArrayList<>(names(user).values());
    }

    /** The user's own recent attendance (first page only). */
    public List<JsonNode> myAttendance(CurrentUser user) {
        return horilla.getAll("/api/v1/attendance/my-attendance/", user.token(), 1);
    }

    private Map<Integer, String> names(CurrentUser user) {
        Map<Integer, String> out = new LinkedHashMap<>();
        for (JsonNode r : horilla.getAll("/api/v1/employee/list/employees/", user.token())) {
            String full = full(text(r, "employee_first_name"), text(r, "employee_last_name"));
            out.put(r.path("id").asInt(), full == null ? "Unknown" : full);
        }
        return out;
    }

    private static LeaveItem leaveItem(JsonNode r, String employee) {
        return new LeaveItem(employee, r.path("leave_type_id").path("name").asString(), r.path("start_date").asString(),
                r.path("end_date").asString(), r.path("requested_days").asDouble(), r.path("status").asString());
    }

    private static String text(JsonNode r, String field) {
        JsonNode v = r.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }

    private static String full(String first, String last) {
        String name = ((first == null ? "" : first) + " " + (last == null ? "" : last)).trim();
        return name.isEmpty() ? null : name;
    }
}
