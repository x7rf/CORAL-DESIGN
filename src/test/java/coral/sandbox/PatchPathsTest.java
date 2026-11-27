package coral.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class PatchPathsTest {

    @Test
    void readsTheFilesADiffTouches() {
        String diff = """
                diff --git a/src/main/java/bank/admin/StatementService.java b/src/main/java/bank/admin/StatementService.java
                --- a/src/main/java/bank/admin/StatementService.java\t2026-11-27
                +++ b/src/main/java/bank/admin/StatementService.java\t2026-11-27
                @@ -1 +1 @@
                -a
                +b
                --- /dev/null
                +++ b/src/main/java/bank/admin/NewHelper.java
                @@ -0,0 +1 @@
                +class NewHelper {}
                --- a/src/main/java/bank/admin/Old.java
                +++ /dev/null
                @@ -1 +0,0 @@
                -class Old {}
                """;
        assertThat(PatchPaths.files(diff)).containsExactly("src/main/java/bank/admin/StatementService.java",
                "src/main/java/bank/admin/NewHelper.java", "src/main/java/bank/admin/Old.java");
        assertThat(PatchPaths.files("just text")).isEmpty();
    }

    @Test
    void onlyApplicationJavaSourceMayChange() {
        assertThat(PatchPaths.forbidden(List.of("src/main/java/bank/admin/StatementService.java"))).isEmpty();
        assertThat(PatchPaths.forbidden(List.of("pom.xml", "mvnw", ".mvn/wrapper/maven-wrapper.properties",
                "src/test/java/bank/admin/AdminWebTest.java", "src/main/resources/application.properties",
                "src/main/java/../../pom.xml", "src/main/java/bank/admin/notes.txt", "Dockerfile")))
                .hasSize(8);
    }
}
