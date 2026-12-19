package org.studyeasy.hrassistant.auth;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.studyeasy.hrassistant.horilla.HorillaClient;
import org.studyeasy.hrassistant.horilla.HorillaException;
import org.studyeasy.hrassistant.web.ApiException;
import tools.jackson.databind.JsonNode;

/**
 * Who a Horilla token belongs to: Horilla's own answer, the only source of who someone is. The chat panel's
 * requests (AuthInterceptor) and the MCP sign-in (hr-mcp) both ask it here.
 */
@Component
public class Identity {

    private final HorillaClient horilla;

    public Identity(HorillaClient horilla) {
        this.horilla = horilla;
    }

    public CurrentUser whoIs(String token) {
        try {
            JsonNode home = horilla.get("/api/v1/mobile/home/", token);
            JsonNode employee = home.get("employee");
            JsonNode capabilities = home.path("capabilities");
            Map<String, Boolean> permissions = new LinkedHashMap<>();
            capabilities.path("permissions").properties()
                    .forEach(e -> permissions.put(e.getKey(), e.getValue().asBoolean()));
            return new CurrentUser(employee.get("id").asInt(), employee.path("name").asString(""),
                    capabilities.path("role").asString("employee"), permissions, token);
        } catch (HorillaException.NotSignedIn | HorillaException.Unavailable e) {
            throw e; // 401 or 503, with Horilla's own plain message
        } catch (HorillaException | NullPointerException | IllegalArgumentException e) {
            throw new ApiException(503, "Horilla sent an answer that could not be read.");
        }
    }
}
