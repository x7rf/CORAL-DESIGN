package coral.sandbox;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

import coral.worker.StageFailure;

/**
 * The target's source, as revisions. A revision is a read-only snapshot of the bank's build inputs (pom.xml, the
 * Maven Wrapper and src/), named after a SHA-256 of their content. A cycle fixes its revision when it is diagnosed;
 * its baseline and every candidate start from a clean copy of that same snapshot.
 */
@Component
public class TargetSource {

    /** A snapshot of the bank's source. Paths are relative to the bank folder, such as src/main/java/.... */
    public record Snapshot(String revision, Path root) {

        public boolean exists(String relative) {
            Path file = resolve(relative);
            return file != null && Files.isRegularFile(file);
        }

        public List<String> lines(String relative) {
            Path file = resolve(relative);
            if (file == null || !Files.isRegularFile(file)) {
                throw new StageFailure(relative + " does not exist in revision " + revision);
            }
            try {
                return Files.readAllLines(file, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new StageFailure("cannot read " + relative + " in revision " + revision);
            }
        }

        public String read(String relative) {
            return String.join("\n", lines(relative)) + "\n";
        }

        private Path resolve(String relative) {
            Path file = root.resolve(relative).normalize();
            return file.startsWith(root) ? file : null;
        }
    }

    private final SandboxProperties properties;

    public TargetSource(SandboxProperties properties) {
        this.properties = properties;
    }

    /** The revision of the source as it is now; the snapshot is created the first time. */
    public synchronized Snapshot current() {
        Path source = properties.source();
        if (!Files.isRegularFile(source.resolve("pom.xml"))) {
            throw new StageFailure("the target source is not available at " + source.toAbsolutePath());
        }
        String revision = revisionOf(source);
        Path snapshot = revisions().resolve(revision);
        if (!Files.isDirectory(snapshot)) {
            Path partial = revisions().resolve(revision + ".partial");
            FileSystemUtils.deleteRecursively(partial.toFile());
            copyBuildInputs(source, partial);
            move(partial, snapshot);
        }
        return new Snapshot(revision, snapshot);
    }

    /** A revision saved earlier. */
    public Snapshot revision(String revision) {
        Path snapshot = revisions().resolve(revision);
        if (!revision.matches("src-[0-9a-f]{12}") || !Files.isDirectory(snapshot)) {
            throw new StageFailure("revision " + revision + " is no longer available in " + revisions());
        }
        return new Snapshot(revision, snapshot);
    }

    /** Copies a snapshot's files into a new folder, such as a validator job's input. */
    public static void copy(Snapshot snapshot, Path target) {
        copyBuildInputs(snapshot.root(), target);
    }

    private Path revisions() {
        return properties.workDir().resolve("revisions");
    }

    static String revisionOf(Path source) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (Path file : buildInputs(source)) {
                sha.update(source.relativize(file).toString().replace('\\', '/').getBytes(StandardCharsets.UTF_8));
                sha.update((byte) 0);
                sha.update(Files.readAllBytes(file));
                sha.update((byte) 0);
            }
            return "src-" + HexFormat.of().formatHex(sha.digest()).substring(0, 12);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** pom.xml, mvnw, mvnw.cmd, .mvn/** and src/**, sorted; never build output. */
    private static List<Path> buildInputs(Path source) throws IOException {
        try (Stream<Path> files = Files.walk(source)) {
            return files.filter(Files::isRegularFile).filter(file -> {
                String path = source.relativize(file).toString().replace('\\', '/');
                return path.equals("pom.xml") || path.equals("mvnw") || path.equals("mvnw.cmd")
                        || path.startsWith(".mvn/") || path.startsWith("src/");
            }).sorted().toList();
        }
    }

    private static void copyBuildInputs(Path from, Path to) {
        try {
            for (Path file : buildInputs(from)) {
                Path target = to.resolve(from.relativize(file).toString());
                Files.createDirectories(target.getParent());
                Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            }
        } catch (IOException e) {
            throw new StageFailure("could not copy the target source: " + e.getMessage(), e);
        }
    }

    private static void move(Path from, Path to) {
        try {
            Files.createDirectories(to.getParent());
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new StageFailure("could not save the source revision: " + e.getMessage(), e);
        }
    }
}
