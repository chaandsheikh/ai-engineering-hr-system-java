package org.studyeasy.hrassistant.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import org.junit.jupiter.api.Test;
import org.studyeasy.hrassistant.support.ApiTest;

/** hr-assistant carries the MCP starter for hr-mcp, but never opens /mcp or the OAuth routes itself. */
class NoMcpInTheAssistantTest extends ApiTest {

    @Test
    void the_assistant_has_no_mcp_endpoint_and_no_oauth_endpoints() throws Exception {
        for (String path : new String[] {"/mcp", "/register", "/token", "/authorize", "/.well-known/oauth-authorization-server",
                "/oauth/bridge/logout"}) {
            assertThat(mvc.perform(post(path).contentType("application/json").content("{}")).andReturn().getResponse().getStatus())
                    .as(path).isIn(404, 405);
        }
    }
}
