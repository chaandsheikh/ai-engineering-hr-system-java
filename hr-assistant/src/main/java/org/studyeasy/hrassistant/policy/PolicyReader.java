package org.studyeasy.hrassistant.policy;

import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.horilla.HorillaClient;
import org.studyeasy.hrassistant.horilla.HorillaException;
import tools.jackson.databind.JsonNode;

/**
 * Asks Horilla, with the person's own token and every time, who they are for the policies: what they may
 * manage and which documents they may read. Never the model, the browser or a document.
 */
@Component
public class PolicyReader {

    private static final Logger log = LoggerFactory.getLogger(PolicyReader.class);

    // employee.add_policy also marks who may read "HR only" documents: Horilla's API has no other sign of who works in HR.
    public static final String ADD = "employee.add_policy";
    public static final String CHANGE = "employee.change_policy";
    public static final String DELETE = "employee.delete_policy";

    private final HorillaClient horilla;

    public PolicyReader(HorillaClient horilla) {
        this.horilla = horilla;
    }

    /** Horilla answers 200 with an empty body for yes and 400 for no. Only 200 is a yes. */
    public boolean hasPermission(CurrentUser user, String permission) {
        int status = horilla.status("/api/v1/base/check-user-level?perm=" + permission, user.token());
        if (status != 200) {
            log.info("policy permission perm={} status={}", permission, status);
        }
        return status == 200;
    }

    /** Company, office and contract type from the person's own work record. Everything else is dropped here. */
    public Reader readProfile(CurrentUser user) {
        try {
            JsonNode me = horilla.get("/api/v1/employee/employees/" + user.employeeId() + "/", user.token());
            JsonNode record = me.path("employee_work_info_id");
            // Horilla sends this id as a number or as text ("2"), depending on the record.
            int recordId = record.isInt() ? record.asInt() : parse(record.asString(""));
            if (recordId == 0) {
                return new Reader();
            }
            JsonNode work = horilla.get("/api/v1/employee/employee-work-information/" + recordId + "/",
                    user.token());
            if (work.path("employee_id").asInt(-1) != user.employeeId()) {
                return new Reader();
            }
            JsonNode company = work.path("company_id");
            return new Reader(company.isInt() ? company.asInt() : null, work.path("company_name").asString(""),
                    blankToNull(work.path("location").asString("")),
                    blankToNull(work.path("employee_type_name").asString("")), false);
        } catch (HorillaException.NotSignedIn e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("no policy reader facts employee={}", user.employeeId());
            return new Reader();
        }
    }

    /** The profile and the HR flag, asked at the same time. */
    public Reader readReader(CurrentUser user) {
        CompletableFuture<Boolean> hr = CompletableFuture.supplyAsync(() -> hasPermission(user, ADD));
        Reader profile = readProfile(user);
        return profile.withHr(hr.join());
    }

    private static int parse(String text) {
        try {
            return Integer.parseInt(text.strip());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }
}
