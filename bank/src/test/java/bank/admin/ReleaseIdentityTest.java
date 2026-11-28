package bank.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** /version reports the release id from its file and the running jar's checksum; the demo switch is off by default. */
class ReleaseIdentityTest {
    @TempDir Path dir;

    @Test
    void versionReportsTheReleaseIdAndTheJarChecksum() throws Exception {
        Path release = Files.writeString(dir.resolve("RELEASE"), "src-0123456789ab\n");
        Path jar = Files.writeString(dir.resolve("bank.jar"), "abc");
        var body = new Version(release.toString(), jar.toString()).version();
        assertThat(body).containsEntry("version", "src-0123456789ab")
                .containsEntry("jarSha256", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void aMissingOrMalformedReleaseIdIsUnknown() throws Exception {
        assertThat(Version.release(dir.resolve("missing"))).isEqualTo("unknown");
        assertThat(Version.release(Files.writeString(dir.resolve("RELEASE"), "v1.2"))).isEqualTo("unknown");
        assertThat(Version.sha256(dir.resolve("missing.jar"))).isNull();
    }

    @Test
    void theDemoHealthSwitchIsClearedAtStartupAndOnlyOnWhileItsFileExists() throws Exception {
        Path flag = Files.writeString(dir.resolve("unhealthy"), "");
        DemoHealthSwitch demo = new DemoHealthSwitch(flag.toString());
        assertThat(flag).doesNotExist();
        assertThat(demo.on()).isFalse();
        Files.writeString(flag, "");
        assertThat(demo.on()).isTrue();
        assertThat(new DemoHealthSwitch("").on()).isFalse();
    }
}
