package org.studyeasy.hrassistant.config;

import java.time.Duration;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** The two outgoing HTTP clients: one for Horilla, one for the speech container. */
@Configuration
public class HttpClientConfig {

    @Bean
    public RestClient horillaRestClient(AssistantProperties props) {
        return horilla(props, true);
    }

    /**
     * The same, for the writes of Phase 6, with the client's own retries switched off. Apache's default retries
     * a PUT or a DELETE whose answer was lost, which would hide that the first one went through: a lost answer
     * must reach our code, which then looks for its request key before it writes again.
     */
    @Bean
    public RestClient horillaWriteClient(AssistantProperties props) {
        return horilla(props, false);
    }

    private static RestClient horilla(AssistantProperties props, boolean retries) {
        RestClient.Builder builder = RestClient.builder()
                .baseUrl(props.horillaBaseUrl())
                .requestFactory(factory(Duration.ofSeconds(3), Duration.ofSeconds(props.requestTimeoutSeconds()), retries));
        // Horilla's ALLOWED_HOSTS does not list the Docker service name "web",
        // so we send Horilla's own public host name instead.
        if (props.horillaHostHeader() != null && !props.horillaHostHeader().isBlank()) {
            builder.defaultHeader("Host", props.horillaHostHeader());
        }
        return builder.build();
    }

    @Bean
    public RestClient speechRestClient(AssistantProperties props) {
        Duration timeout = Duration.ofMillis((long) (props.voice().timeoutSeconds() * 1000));
        return RestClient.builder()
                .baseUrl(props.voice().speechUrl())
                .requestFactory(factory(Duration.ofSeconds(3), timeout, true))
                .build();
    }

    // Apache HttpClient, because the JDK client refuses to set the Host header.
    // Redirects are off: a redirect from Horilla means "go to the login page", not an answer.
    private static HttpComponentsClientHttpRequestFactory factory(Duration connect, Duration read, boolean retries) {
        var connections = PoolingHttpClientConnectionManagerBuilder.create()
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.ofMilliseconds(connect.toMillis())).build())
                .build();
        var builder = HttpClients.custom().setConnectionManager(connections).disableRedirectHandling();
        if (!retries) {
            builder.disableAutomaticRetries();
        }
        var client = builder.build();
        var factory = new HttpComponentsClientHttpRequestFactory(client);
        factory.setReadTimeout(read);
        return factory;
    }
}
