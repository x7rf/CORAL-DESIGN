package coral.detection;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.sun.net.httpserver.HttpServer;

import coral.TestDatabase;
import coral.detection.HealthMonitor.Outcome;

/** FR-02 and D-08 against a stub health endpoint: OK, non-OK replies, a timeout and a refused connection. */
@SpringBootTest(properties = {"coral.worker.enabled=false", "coral.target.enabled=false"})
class HealthMonitorTest {

    private static final String DB = TestDatabase.freshUrl("health");
    private static HttpServer server;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB);
    }

    @Autowired HealthObservations observations;

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/up", ex -> reply(ex, 200, "{\"status\":\"UP\"}"));
        server.createContext("/down", ex -> reply(ex, 503, "{\"status\":\"DOWN\"}"));
        server.createContext("/ok-but-down", ex -> reply(ex, 200, "{\"status\":\"DOWN\"}"));
        server.createContext("/slow", ex -> {
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            reply(ex, 200, "{\"status\":\"UP\"}");
        });
        server.start();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    @Test
    void okIsHttp200WithStatusUpAndIsRecordedWithItsTime() {
        assertThat(monitor("/up", 2000).check()).isEqualTo(new Outcome(true, "OK (200, status UP)"));
        assertThat(observations.latest()).hasValueSatisfying(o -> {
            assertThat(o.ok()).isTrue();
            assertThat(o.detail()).isEqualTo("OK (200, status UP)");
            assertThat(o.checkedAt()).isNotNull();
        });
    }

    @Test
    void aNonOkReplyIsAFailedCheck() {
        assertThat(monitor("/down", 2000).check()).isEqualTo(new Outcome(false, "non-OK (503)"));
        assertThat(observations.latest()).hasValueSatisfying(o -> assertThat(o.ok()).isFalse());
        assertThat(monitor("/ok-but-down", 2000).check()).isEqualTo(new Outcome(false, "non-OK (200, status DOWN)"));
    }

    @Test
    void noReplyWithinTheTimeoutIsAFailedCheck() {
        long start = System.nanoTime();
        Outcome outcome = monitor("/slow", 300).check();
        assertThat(outcome).isEqualTo(new Outcome(false, "no reply (timed out after 300 ms)"));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(1200));
        assertThat(observations.latest()).hasValueSatisfying(o -> assertThat(o.detail()).isEqualTo("no reply (timed out after 300 ms)"));
    }

    @Test
    void aRefusedConnectionIsAFailedCheck() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        HealthMonitor monitor = new HealthMonitor(target(URI.create("http://127.0.0.1:" + closedPort + "/health"), 2000), observations);
        assertThat(monitor.check()).isEqualTo(new Outcome(false, "no reply (connection refused)"));
    }

    private HealthMonitor monitor(String path, long timeoutMillis) {
        URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
        return new HealthMonitor(target(url, timeoutMillis), observations);
    }

    private static TargetProperties target(URI url, long timeoutMillis) {
        return new TargetProperties(true, url, Duration.ofMillis(timeoutMillis), null, null, null, null, false);
    }

    private static void reply(com.sun.net.httpserver.HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
