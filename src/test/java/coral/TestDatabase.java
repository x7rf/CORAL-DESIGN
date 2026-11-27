package coral;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Every test class gets its own SQLite file under target/test-db, because append-only tables cannot be cleaned. */
public final class TestDatabase {

    private TestDatabase() {
    }

    public static String freshUrl(String name) {
        return "jdbc:sqlite:" + freshFile(name);
    }

    private static final java.util.concurrent.atomic.AtomicInteger NEXT = new java.util.concurrent.atomic.AtomicInteger();

    /** A unique, letters-only tag. Error messages are de-duplicated with digits masked (D-09), so tags avoid digits. */
    public static String uniqueTag() {
        int n = NEXT.getAndIncrement() + 1;
        StringBuilder tag = new StringBuilder();
        while (n > 0) {
            n--;
            tag.append((char) ('a' + n % 26));
            n /= 26;
        }
        return "case-" + tag.reverse();
    }

    public static Path freshFile(String name) {
        try {
            Path dir = Files.createDirectories(Path.of("target", "test-db"));
            return dir.resolve(name + "-" + System.nanoTime() + ".db");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
