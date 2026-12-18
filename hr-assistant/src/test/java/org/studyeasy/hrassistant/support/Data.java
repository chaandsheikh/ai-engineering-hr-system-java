package org.studyeasy.hrassistant.support;

/** The JSON Horilla sends for Maya in the Northwind data. */
public final class Data {

    private Data() {}

    public static final String SECRET = "ssssssssssssssssssssssssssssssssssssssss";
    public static final String TOKEN = "maya-token";

    public static final String MAYA_HOME =
            "{\"employee\":{\"id\":25,\"name\":\"Maya Collins\"},"
                    + "\"capabilities\":{\"role\":\"employee\",\"permissions\":{\"approve_leave\":false}}}";

    public static String page(String... rows) {
        return "{\"count\":" + rows.length + ",\"next\":null,\"previous\":null,\"results\":["
                + String.join(",", rows) + "]}";
    }

    public static final String BALANCES = page(
            "{\"leave_type_id\":{\"name\":\"Annual Leave\"},\"available_days\":12.0}",
            "{\"leave_type_id\":{\"name\":\"Sick Leave\"},\"available_days\":10.0}");

    public static final String NAMES = page(
            "{\"id\":25,\"employee_first_name\":\"Maya\",\"employee_last_name\":\"Collins\"}",
            "{\"id\":24,\"employee_first_name\":\"Jordan\",\"employee_last_name\":\"Lee\"}");

    public static final String MAYA_WORK = page(
            "{\"employee_id\":25,\"job_position_name\":\"Customer Success Specialist\","
                    + "\"department_name\":\"Customer Success\",\"reporting_manager_first_name\":\"Jordan\","
                    + "\"reporting_manager_last_name\":\"Lee\",\"location\":\"London\",\"date_joining\":\"2024-04-01\","
                    + "\"basic_salary\":3900,\"email\":\"maya@northwind.example\",\"mobile\":\"+44\"}");

    public static final String NO_REQUESTS = page();

    /** The employee record and the work record the policy search reads for the reader's facts (Maya: London). */
    public static final String MAYA_RECORD = "{\"id\":25,\"employee_work_info_id\":7}";
    public static final String MAYA_WORK_RECORD = "{\"employee_id\":25,\"company_id\":1,"
            + "\"company_name\":\"Northwind Analytics\",\"location\":\"London\",\"employee_type_name\":\"Full-time\","
            + "\"basic_salary\":3900}";
}
