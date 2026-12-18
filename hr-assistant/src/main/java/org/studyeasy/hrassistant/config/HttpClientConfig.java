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
        RestClient.Builder builder = RestClient.builder()
                .baseUrl(props.horillaBaseUrl())
                .requestFactory(factory(Duration.ofSeconds(3), Duration.ofSeconds(props.requestTimeoutSeconds())));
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
                .requestFactory(factory(Duration.ofSeconds(3), timeout))
                .build();
    }

    // Apache HttpClient, because the JDK client refuses to set the Host header.
    // Redirects are off: a redirect from Horilla means "go to the login page", not an answer.
    private static HttpComponentsClientHttpRequestFactory factory(Duration connect, Duration read) {
        var connections = PoolingHttpClientConnectionManagerBuilder.create()
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.ofMilliseconds(connect.toMillis())).build())
                .build();
        var client = HttpClients.custom().setConnectionManager(connections).disableRedirectHandling().build();
        var factory = new HttpComponentsClientHttpRequestFactory(client);
        factory.setReadTimeout(read);
        return factory;
    }
}
