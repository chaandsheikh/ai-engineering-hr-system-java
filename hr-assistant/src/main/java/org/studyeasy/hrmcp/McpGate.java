package org.studyeasy.hrmcp;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The door of /mcp: a body over 64 KiB is refused (413), and a call without one of OUR tokens, made for this server, is
 * refused with 401 and the address of the resource metadata, which is where a client starts to sign in. The checked
 * sign-in travels with the request to the tools (see McpConfig); the token itself goes nowhere else.
 */
@Component
public class McpGate extends OncePerRequestFilter {

    static final String SESSION = "hr-mcp.session";
    static final int BODY_LIMIT = 65_536;

    private final McpStore store;
    private final McpProperties props;

    public McpGate(McpStore store, McpProperties props) {
        this.store = store;
        this.props = props;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().equals("/mcp");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getContentLengthLong() > BODY_LIMIT) {
            fail(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, "{\"error\":\"request too large\"}", null);
            return;
        }
        String header = request.getHeader("Authorization");
        McpSession session = null;
        if (header != null && header.regionMatches(true, 0, "Bearer ", 0, 7) && header.length() < 400) {
            session = store.session(header.substring(7).trim()).filter(s -> s.resource().equals(props.resource())
                    && s.scopes().contains(OAuthServer.SCOPE)).orElse(null);
        }
        if (session == null) {
            String meta = props.issuer() + "/.well-known/oauth-protected-resource/mcp";
            fail(response, HttpServletResponse.SC_UNAUTHORIZED, "{\"error\":\"invalid_token\"}",
                    "Bearer " + (header == null ? "" : "error=\"invalid_token\", ") + "resource_metadata=\"" + meta
                            + "\", scope=\"" + OAuthServer.SCOPE + "\"");
            return;
        }
        request.setAttribute(SESSION, session);
        if (request.getContentLengthLong() < 0 && request.getHeader("Transfer-Encoding") != null) {
            byte[] body = request.getInputStream().readNBytes(BODY_LIMIT + 1);  // chunked: no declared length
            if (body.length > BODY_LIMIT) {
                fail(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, "{\"error\":\"request too large\"}", null);
                return;
            }
            request = new Buffered(request, body);
        }
        chain.doFilter(request, response);
    }

    private static void fail(HttpServletResponse response, int status, String body, String challenge) throws IOException {
        response.setStatus(status);
        if (challenge != null) {
            response.setHeader("WWW-Authenticate", challenge);
        }
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(body);
    }

    private static class Buffered extends HttpServletRequestWrapper {
        private final byte[] body;

        Buffered(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return in.read();
                }

                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {}
            };
        }
    }
}
