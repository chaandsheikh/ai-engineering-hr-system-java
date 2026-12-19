package org.studyeasy.hrmcp;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Import;
import org.studyeasy.hrassistant.auth.Identity;
import org.studyeasy.hrassistant.config.AssistantProperties;
import org.studyeasy.hrassistant.config.HttpClientConfig;
import org.studyeasy.hrassistant.config.SettingsCheck;
import org.studyeasy.hrassistant.horilla.HorillaClient;
import org.studyeasy.hrassistant.horilla.HorillaData;

/**
 * The Horilla MCP server (docs/MCP.md): the same jar as hr-assistant, a second main class. It scans only this package
 * and imports the few classes it shares with the assistant, so it loads no search model, no Claude client, no speech
 * and no scheduler. The profile "mcp" (application-mcp.yml) gives it port 8200 and switches the MCP server on.
 */
@SpringBootApplication
@Import({HorillaClient.class, HorillaData.class, Identity.class, HttpClientConfig.class, SettingsCheck.class})
@EnableConfigurationProperties({AssistantProperties.class, McpProperties.class})
public class HrMcpApplication {

    public static void main(String[] args) {
        new SpringApplicationBuilder(HrMcpApplication.class).profiles("mcp").run(args);
    }
}
