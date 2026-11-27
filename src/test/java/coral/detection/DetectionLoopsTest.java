package coral.detection;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.sun.net.httpserver.HttpServer;

import coral.TestDatabase;
import coral.worker.StageHandler;
import coral.worker.WorkKind;
import coral.worker.WorkQueue.WorkItem;

/**
 * The real schedules: while the worker is stuck in a long repair job, health checks and log collection keep running
 * on their own threads, and a new fault is still detected.
 */
@SpringBootTest(properties = {"coral.worker.enabled=true", "coral.target.enabled=true",
        "coral.health-check-interval=1s", "coral.target.log-poll-interval=200ms"})
class DetectionLoopsTest {

    private static final String DB = TestDatabase.freshUrl("loops");
    private static final HttpServer HEALTH = startHealthStub();
    private static final Path LOG = tempLog();
    static final CountDownLatch JOB_STARTED = new CountDownLatch(1);
    static final CountDownLatch RELEASE_JOB = new CountDownLatch(1);

    @DynamicPropertySource
    static void target(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB);
        registry.add("coral.target.health-url", () -> "http://127.0.0.1:" + HEALTH.getAddress().getPort() + "/health");
        registry.add("coral.target.log-file", LOG::toString);
    }

    @TestConfiguration
    static class BlockingRepairJob {
        @Bean
        StageHandler blockingAnalyze() {
            return new StageHandler() {
                @Override public WorkKind kind() {
                    return WorkKind.ANALYZE;
                }

                @Override public void handle(WorkItem item) throws InterruptedException {
                    JOB_STARTED.countDown();
                    RELEASE_JOB.await(60, TimeUnit.SECONDS);
                }
            };
        }
    }

    @Autowired JdbcClient jdbc;

    @AfterAll
    static void cleanUp() {
        RELEASE_JOB.countDown();
        HEALTH.stop(0);
    }

    @Test
    void healthChecksAndLogCollectionKeepRunningWhileARepairJobBlocks() throws Exception {
        String first = TestDatabase.uniqueTag();
        BankLog.append(LOG, BankLog.unmatched(Instant.now(), first) + "\n");

        // The fault is detected and its first job starts, then blocks the worker thread.
        assertThat(JOB_STARTED.await(15, TimeUnit.SECONDS)).as("worker picked up the ANALYZE job").isTrue();
        long checksBefore = count("SELECT count(*) FROM health_check");
        long cyclesBefore = count("SELECT count(*) FROM repair_cycle");

        // While it is blocked: a second fault is still detected and health checks are still recorded.
        String second = TestDatabase.uniqueTag();
        Instant logged = Instant.now();
        BankLog.append(LOG, BankLog.unmatched(logged, second) + "\n");
        assertThat(waitFor(() -> count("SELECT count(*) FROM repair_cycle") == cyclesBefore + 1, Duration.ofSeconds(5)))
                .as("second fault detected while the worker is busy").isTrue();
        assertThat(waitFor(() -> count("SELECT count(*) FROM health_check") >= checksBefore + 2, Duration.ofSeconds(5)))
                .as("health checks continue while the worker is busy").isTrue();
        assertThat(RELEASE_JOB.getCount()).as("the job is still blocked").isEqualTo(1);
        assertThat(jdbc.sql("SELECT ok FROM health_check ORDER BY id DESC LIMIT 1").query(Integer.class).single()).isEqualTo(1);
        String detectedAt = jdbc.sql("""
                SELECT s.changed_at FROM status_change s JOIN repair_cycle c ON c.id = s.cycle_id
                WHERE c.error_message LIKE ? AND s.from_status IS NULL""").param("%" + second).query(String.class).single();
        assertThat(Duration.between(logged, Instant.parse(detectedAt))).isLessThan(Duration.ofSeconds(1));
        RELEASE_JOB.countDown();
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private static boolean waitFor(BooleanSupplier condition, Duration limit) throws InterruptedException {
        long end = System.nanoTime() + limit.toNanos();
        while (System.nanoTime() < end) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private static HttpServer startHealthStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/health", exchange -> {
                byte[] body = "{\"status\":\"UP\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Path tempLog() {
        try {
            return Files.createTempDirectory("coral-loops").resolve("bank.log");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
