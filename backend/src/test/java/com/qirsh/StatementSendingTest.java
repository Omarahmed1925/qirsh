package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.TomcatConnectorCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.TestPropertySource;

/** How long someone can keep a statement from being sent, over a real connection. MockMvc has none. */
@IntegrationTest
@TestPropertySource(properties = {"app.statements.send-within=4s", "server.tomcat.connection-timeout=1500ms"})
class StatementSendingTest extends ApiTestSupport {

    @TestConfiguration
    static class SmallBuffers {
        /** Otherwise the operating system may take the whole file, and then nothing is left to wait for. */
        @Bean
        TomcatConnectorCustomizer smallBuffers() {
            return connector -> connector.setProperty("socket.txBufSize", "8192");
        }
    }

    @LocalServerPort int port;

    /** This one always reads a little, so only the total time stops it. */
    @Test
    @Timeout(60)
    void aSlowReaderIsCutOffAndSeesThatTheFileIsNotComplete() throws Exception {
        String login = loginWithALongMonth();
        long started = System.nanoTime();
        try (var reader = new Reader(login)) {
            int read = 0;
            while (statusOf(login) == 429) {
                read += reader.read(2_048);
                Thread.sleep(50);
            }
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThan(Duration.ofSeconds(3));
            assertThat(read + reader.readToTheEnd()).isLessThan(reader.contentLength);
        }
    }

    /** The web server gives up on this one by itself, long before the total time is over. */
    @Test
    @Timeout(60)
    void someoneWhoStopsReadingIsCutOffSooner() throws Exception {
        String login = loginWithALongMonth();
        long started = System.nanoTime();
        try (var reader = new Reader(login)) {
            assertThat(statusOf(login)).isEqualTo(429);
            while (statusOf(login) == 429) {
                Thread.sleep(50);
            }
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(3_500));
            assertThat(reader.readToTheEnd()).isLessThan(reader.contentLength);
        }
    }

    @Test
    @Timeout(60)
    void anyoneElseGetsTheWholeFile() throws Exception {
        try (var reader = new Reader(loginWithALongMonth())) {
            assertThat(reader.readToTheEnd()).isEqualTo(reader.contentLength);
        }
    }

    private String loginWithALongMonth() throws Exception {
        String email = newEmail(), login = register(email);
        StatementTest.addManyTransfers(db, email, 10_000);
        return login;
    }

    private int statusOf(String login) throws Exception {
        try (var http = HttpClient.newHttpClient()) {
            return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/statements/2026-03?format=csv"))
                    .header("Authorization", "Bearer " + login).build(), BodyHandlers.discarding()).statusCode();
        }
    }

    /** Downloads the month, and reads only when it's told to. */
    private class Reader implements AutoCloseable {

        final int contentLength;
        private final Socket socket = new Socket();
        private final InputStream in;

        Reader(String login) throws IOException {
            socket.setReceiveBufferSize(4_096);
            socket.connect(new InetSocketAddress("127.0.0.1", port));
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write("""
                    GET /statements/2026-03?format=csv HTTP/1.1\r
                    Host: localhost\r
                    Authorization: Bearer %s\r
                    \r
                    """.formatted(login).getBytes(StandardCharsets.US_ASCII));
            in = socket.getInputStream();
            var head = new StringBuilder();
            while (head.indexOf("\r\n\r\n") < 0) {
                int next = in.read();
                assertThat(next).as("ended after: " + head).isNotNegative();
                head.append((char) next);
            }
            assertThat(head).startsWith("HTTP/1.1 200");
            var length = Pattern.compile("(?i)\r\ncontent-length: (\\d+)\r\n").matcher(head);
            assertThat(length.find()).as(head.toString()).isTrue();
            contentLength = Integer.parseInt(length.group(1));
        }

        /** How many bytes came, at most this many. */
        int read(int most) throws IOException {
            return in.readNBytes(most).length;
        }

        /** How many bytes come until the connection ends. */
        int readToTheEnd() throws IOException {
            byte[] some = new byte[8_192];
            int count = 0;
            try {
                for (int n; (n = in.read(some)) >= 0;) {
                    count += n;
                }
            } catch (java.net.SocketException e) {
                // Cut off.
            }
            return count;
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
