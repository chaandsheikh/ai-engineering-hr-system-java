package org.studyeasy.hrassistant.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.studyeasy.hrassistant.config.AssistantProperties;
import org.studyeasy.hrassistant.web.ApiException;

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
    private final Identity identity;

    public AuthInterceptor(AssistantProperties props, Identity identity) {
        this.props = props;
        this.identity = identity;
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
        request.setAttribute(USER, identity.whoIs(token));
        return true;
    }
}
