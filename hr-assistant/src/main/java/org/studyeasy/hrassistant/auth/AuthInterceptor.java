package org.studyeasy.hrassistant.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.studyeasy.hrassistant.config.AssistantProperties;
import org.studyeasy.hrassistant.horilla.HorillaClient;
import org.studyeasy.hrassistant.horilla.HorillaException;
import org.studyeasy.hrassistant.web.ApiException;
import tools.jackson.databind.JsonNode;

/**
 * Runs before every /v1 request, before the body is read:
 * 1. only Horilla's bridge knows the shared secret (X-Assistant-Secret);
 * 2. who is asking is always Horilla's answer for the forwarded token (X-Horilla-Token),
 *    never anything in the request body.
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    public static final String USER = "currentUser";

    private final AssistantProperties props;
    private final HorillaClient horilla;

    public AuthInterceptor(AssistantProperties props, HorillaClient horilla) {
        this.props = props;
        this.horilla = horilla;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String sent = request.getHeader("X-Assistant-Secret");
        byte[] expected = props.sharedSecret().getBytes(StandardCharsets.UTF_8);
        if (sent == null || !MessageDigest.isEqual(sent.getBytes(StandardCharsets.UTF_8), expected)) {
            throw new ApiException(401, "Not allowed");
        }
        String token = request.getHeader("X-Horilla-Token");
        if (token == null || token.isEmpty()) {
            throw new ApiException(401, "Please sign in to Horilla again.");
        }
        request.setAttribute(USER, identify(token));
        return true;
    }

    private CurrentUser identify(String token) {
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
