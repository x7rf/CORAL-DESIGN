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

import coral.deployment.BankRuntime;
import coral.worker.StageFailure;

/**
 * The target's source, as revisions. A revision is a read-only snapshot of the bank's build inputs (pom.xml, the
 * Maven Wrapper and src/), named after a SHA-256 of their content: src- plus 12 hex digits. The same id is the bank's
 * release id (D-11): bank/release-id.sh computes it when the bank image is built, the validator computes it for each
 * patched release, and the bank reports it on /version. A cycle fixes its revision when it is diagnosed; its baseline
 * and every candidate start from a clean copy of that same snapshot.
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

    private static final java.util.regex.Pattern REVISION = java.util.regex.Pattern.compile("src-[0-9a-f]{12}");

    private final SandboxProperties properties;
    private final BankRuntime bank;

    public TargetSource(SandboxProperties properties, BankRuntime bank) {
        this.properties = properties;
        this.bank = bank;
    }

    /**
     * The source of the release the bank is running now, read from its /version (never cached, D-11). A release CORAL
     * deployed was saved when it was validated; the release built from the team's source folder is snapshotted from it.
     */
    public synchronized Snapshot current() {
        String running = bank.version().map(BankRuntime.BankVersion::version)
                .orElseThrow(() -> new StageFailure("cannot read the running bank release from its /version"));
        return ofRelease(running);
    }

    /** The source of a release: saved when CORAL validated it, or the team's source folder when that is the release. */
    public synchronized Snapshot ofRelease(String release) {
        if (release == null || !REVISION.matcher(release).matches()) {
            throw new StageFailure("the bank reports release '" + release + "', which is not a release id; rebuild the bank image");
        }
        Path saved = revisions().resolve(release);
        if (Files.isDirectory(saved)) {
            return new Snapshot(release, saved);
        }
        Snapshot folder = sourceFolder();
        if (!folder.revision().equals(release)) {
            throw new StageFailure("the bank release " + release + " has no saved source, and the source folder is "
                    + folder.revision() + "; rebuild the bank image from the source folder");
        }
        return folder;
    }

    /** Saves a release's source (a validated candidate) under its revision, checking that the id matches. */
    public synchronized Snapshot save(Path source, String revision) {
        Path snapshot = revisions().resolve(revision);
        if (!Files.isDirectory(snapshot)) {
            Path partial = revisions().resolve(revision + ".partial");
            FileSystemUtils.deleteRecursively(partial.toFile());
            copyBuildInputs(source, partial);
            String actual = revisionOf(partial);
            if (!actual.equals(revision)) {
                FileSystemUtils.deleteRecursively(partial.toFile());
                throw new StageFailure("the release source is " + actual + ", not " + revision);
            }
            move(partial, snapshot);
        }
        return new Snapshot(revision, snapshot);
    }

    /** The team's source folder (bank/), snapshotted under its revision the first time. */
    public synchronized Snapshot sourceFolder() {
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

    /** The release id of a folder of build inputs; bank/release-id.sh computes the same value. */
    public static String revisionOf(Path source) {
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
