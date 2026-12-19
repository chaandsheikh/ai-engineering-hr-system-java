package org.studyeasy.hrmcp;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.studyeasy.hrassistant.support.Data;
import org.studyeasy.hrassistant.support.FakeHorilla;
import org.studyeasy.hrassistant.support.FakeHorilla.Reply;

/**
 * Horilla for the MCP tests: each token gets that person's data and nobody else's, as Horilla does; an unknown token is a
 * 401; anything but a GET is a 405 (the server must never write); every call is counted. Ravi is in Bengaluru.
 */
public class McpPeople implements FakeHorilla.Responder {

    public record Call(String method, String path, String token) {}

    public record Person(int id, String name, String role, String balances, String requests, String work) {}

    public final List<Call> calls = new CopyOnWriteArrayList<>();
    public volatile long delayMs;
    private final Map<String, Person> people = new java.util.concurrent.ConcurrentHashMap<>();

    public McpPeople() {
        reset();
    }

    public void reset() {
        delayMs = 0;
        calls.clear();
        people.clear();
        people.put("maya-token", new Person(25, "Maya Collins", "employee",
                balances("Annual Leave", 12.0, "Sick Leave", 10.0),
                Data.page("{\"leave_type_id\":{\"name\":\"Annual Leave\"},\"start_date\":\"2026-12-21\","
                        + "\"end_date\":\"2026-12-22\",\"requested_days\":2.0,\"status\":\"requested\"}"),
                "{\"employee_id\":25,\"job_position_name\":\"Customer Success Specialist\",\"department_name\":"
                        + "\"Customer Success\",\"reporting_manager_first_name\":\"Jordan\",\"reporting_manager_last_name\":"
                        + "\"Lee\",\"location\":\"London\",\"date_joining\":\"2023-04-03\",\"basic_salary\":3900,"
                        + "\"email\":\"maya@northwind.example\"}"));
        people.put("jordan-token", new Person(24, "Jordan Lee", "manager",
                balances("Annual Leave", 15.0, "Sick Leave", 10.0), Data.page(), null));
        people.put("ravi-token", new Person(26, "Ravi Patel", "employee",
                balances("Annual Leave", 7.5, "Sick Leave", 4.0),
                Data.page("{\"leave_type_id\":{\"name\":\"Sick Leave\"},\"start_date\":\"2026-11-03\","
                        + "\"end_date\":\"2026-11-04\",\"requested_days\":2.0,\"status\":\"approved\"}"),
                "{\"employee_id\":26,\"job_position_name\":\"Software Engineer\",\"department_name\":\"Engineering\","
                        + "\"location\":\"Bengaluru\",\"date_joining\":\"2022-01-10\",\"basic_salary\":5100}"));
    }

    public void add(String token, Person person) {
        people.put(token, person);
    }

    public Person person(String token) {
        return people.get(token);
    }

    public static String balances(Object... pairs) {
        String[] rows = new String[pairs.length / 2];
        for (int i = 0; i < rows.length; i++) {
            rows[i] = "{\"leave_type_id\":{\"name\":\"" + pairs[2 * i] + "\"},\"available_days\":" + pairs[2 * i + 1] + "}";
        }
        return Data.page(rows);
    }

    public long leaveReads() {
        return calls.stream().filter(c -> c.path().contains("/leave/")).count();
    }

    @Override
    public Reply respond(String method, String path, String authorization, String body) {
        String token = authorization == null ? "" : authorization.replace("Bearer ", "");
        calls.add(new Call(method, path, token));
        Person p = people.get(token);
        long delay = delayMs;
        if (p == null) {
            return new Reply(401, "{\"detail\":\"token_not_valid\"}", 0, "application/json");
        }
        if (!method.equals("GET")) {
            return new Reply(405, "{}", 0, "application/json");
        }
        String answer = switch (path) {
            case "/api/v1/mobile/home/" -> "{\"employee\":{\"id\":" + p.id() + ",\"name\":\"" + p.name()
                    + "\"},\"capabilities\":{\"role\":\"" + p.role() + "\",\"permissions\":{}}}";
            case "/api/v1/leave/available-leave/" -> p.balances();
            case "/api/v1/leave/user-request/" -> p.requests();
            case "/api/v1/employee/employee-work-information/" -> Data.page(p.work() == null ? "{\"employee_id\":" + p.id() + "}" : p.work());
            case "/api/v1/employee/list/employees/" -> Data.page("{\"id\":" + p.id() + ",\"employee_first_name\":\""
                    + p.name().split(" ")[0] + "\",\"employee_last_name\":\"" + p.name().split(" ")[1] + "\"}");
            default -> null;
        };
        return answer == null ? new Reply(404, "{}", 0, "application/json") : new Reply(200, answer, delay, "application/json");
    }
}
