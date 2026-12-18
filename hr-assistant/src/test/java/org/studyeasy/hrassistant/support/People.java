package org.studyeasy.hrassistant.support;

/** Maya, Ravi and Jordan at a fake Horilla. Maya is the default person; the others are told apart by their token. */
public final class People {

    public static final String MAYA = Data.TOKEN;
    public static final String RAVI = "ravi-token";
    public static final String JORDAN = "jordan-token";
    public static final int MAYA_ID = 25;
    public static final int JORDAN_ID = 24;
    public static final int RAVI_ID = 26;

    private People() {}

    public static void signIn(FakeHorilla horilla) {
        horilla.json("/api/v1/employee/list/employees/", Data.page(
                "{\"id\":25,\"employee_first_name\":\"Maya\",\"employee_last_name\":\"Collins\"}",
                "{\"id\":24,\"employee_first_name\":\"Jordan\",\"employee_last_name\":\"Lee\"}",
                "{\"id\":26,\"employee_first_name\":\"Ravi\",\"employee_last_name\":\"Kumar\"}"));
        horilla.jsonFor(RAVI, "/api/v1/mobile/home/", home(RAVI_ID, "Ravi Kumar", "employee"));
        horilla.jsonFor(RAVI, "/api/v1/employee/employee-work-information/", Data.page(work(RAVI_ID)));
        horilla.jsonFor(JORDAN, "/api/v1/employee/employee-work-information/", Data.page(work(MAYA_ID), work(RAVI_ID)));
        jordanManages(horilla, true);
    }

    public static String home(int id, String name, String role) {
        return "{\"employee\":{\"id\":" + id + ",\"name\":\"" + name + "\"},\"capabilities\":{\"role\":\"" + role
                + "\",\"permissions\":{\"approve_leave\":" + role.equals("manager") + "}}}";
    }

    private static String work(int id) {
        return "{\"employee_id\":" + id + ",\"job_position_name\":\"Analyst\",\"reporting_manager_first_name\":"
                + "\"Jordan\",\"reporting_manager_last_name\":\"Lee\",\"location\":\"London\"}";
    }

    /** Jordan is Ravi's manager and sees his leave requests, or is not and gets a 403 from Horilla. */
    public static void jordanManages(FakeHorilla horilla, boolean yes) {
        horilla.jsonFor(JORDAN, "/api/v1/mobile/home/", home(JORDAN_ID, "Jordan Lee", yes ? "manager" : "employee"));
        if (yes) {
            horilla.jsonFor(JORDAN, "/api/v1/leave/request/", Data.page("{\"employee_id\":{\"full_name\":\"Ravi Kumar\"},"
                    + "\"leave_type_id\":{\"name\":\"Annual Leave\"},\"start_date\":\"2026-12-14\","
                    + "\"end_date\":\"2026-12-15\",\"requested_days\":2,\"status\":\"approved\"}"));
        } else {
            horilla.jsonFor(JORDAN, "/api/v1/leave/request/", 403, "{\"detail\":\"no\"}");
        }
    }
}
