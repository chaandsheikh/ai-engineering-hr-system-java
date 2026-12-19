package org.studyeasy.hrmcp;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpTransportContextExtractor;
import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;
import io.modelcontextprotocol.server.transport.ServerHttpHeaderValidator;
import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.servlet.function.ServerRequest;
import org.studyeasy.hrassistant.config.AssistantProperties;
import org.studyeasy.hrassistant.horilla.HorillaData;
import tools.jackson.databind.json.JsonMapper;

@Configuration
@EnableScheduling
public class McpConfig {

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    Sealer sealer(AssistantProperties assistant) {
        return new Sealer(assistant.sharedSecret());
    }

    @Bean
    McpTools mcpTools(McpProperties props, McpStore store, HorillaData data, JsonMapper json, Clock clock) {
        return new McpTools(props, store, data, json, clock);
    }

    /** What reaches a tool from the HTTP request: the sign-in McpGate checked, nothing the client can choose. */
    @Bean
    McpTransportContextExtractor<ServerRequest> signInExtractor() {
        return request -> {
            Object session = request.servletRequest().getAttribute(McpGate.SESSION);
            return session == null ? McpTransportContext.EMPTY : McpTransportContext.create(Map.of(McpGate.SESSION, session));
        };
    }

    /** DNS-rebinding protection: only our own addresses as Host, and a browser Origin only from them. */
    @Bean
    ServerHttpHeaderValidator hostAndOrigin(McpProperties props, @Value("${server.port}") int port) {
        List<String> hosts = new ArrayList<>(List.of("localhost:" + port, "127.0.0.1:" + port, "[::1]:" + port, "hr-mcp:" + port));
        List<String> origins = new ArrayList<>(List.of("http://localhost:" + port, "http://127.0.0.1:" + port));
        URI pub = URI.create(props.issuer());
        hosts.add(pub.getPort() < 0 ? pub.getHost() : pub.getHost() + ":" + pub.getPort());
        origins.add(props.issuer());
        for (String extra : props.allowedHosts()) {
            hosts.add(extra);
            origins.add("https://" + extra);
        }
        return DefaultServerTransportSecurityValidator.builder().allowedHosts(hosts).allowedOrigins(origins).build();
    }
}
