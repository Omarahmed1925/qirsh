package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;

/** Which place a request comes from, over real HTTP. MockMvc skips the web server that reads the header. */
@IntegrationTest
class ForwardedForTest {

    private static final int LIMIT = 20;

    @LocalServerPort int port;

    /** The test connects from this computer, which is trusted by default, as a proxy on it would be. */
    @Test
    void takesTheAddressThatATrustedProxyAdded() throws Exception {
        for (int i = 1; i <= LIMIT; i++) {
            assertThat(register(port, "198.51.100." + i + ", 203.0.113.209")).isEqualTo(202);
        }
        assertThat(register(port, "198.51.100.99, 203.0.113.209")).isEqualTo(429);
        assertThat(register(port, "203.0.113.209, 203.0.113.210")).isEqualTo(202);
    }

    @Nested
    @TestPropertySource(properties = "server.tomcat.remoteip.internal-proxies=192.0.2.1")
    class WhenThisComputerIsntATrustedProxy {

        @LocalServerPort int port;

        @Test
        void ignoresTheHeader() throws Exception {
            for (int i = 1; i <= LIMIT; i++) {
                assertThat(register(port, "203.0.113." + i)).isEqualTo(202);
            }
            assertThat(register(port, "203.0.113.99")).isEqualTo(429);
        }
    }

    private static int register(int port, String forwardedFor) throws Exception {
        try (var http = HttpClient.newHttpClient()) {
            return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/auth/register"))
                    .header("Content-Type", "application/json").header("X-Forwarded-For", forwardedFor)
                    .POST(BodyPublishers.ofString("{\"email\":\"%s\"}".formatted(ApiTestSupport.newEmail()))).build(),
                    BodyHandlers.discarding()).statusCode();
        }
    }
}
