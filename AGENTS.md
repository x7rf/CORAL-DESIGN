# CORAL development workflow

Work in `x7rf/CORAL-DESIGN` on `main`. The team uses numbered prompts to build CORAL one stage at a time. When asked to provide a prompt, return its text. When asked to execute a numbered prompt, implement that stage and publish its project changes.

## Backend language

Implement CORAL’s backend in Java. This covers the operator web controllers, fault detection, repair worker, Gemini client, validation orchestration, deployment, and rollback. Record Java as a team requirement in the project documentation.

For a new implementation, use Java 21, Spring Boot MVC, Spring Security, Maven Wrapper, and SQLite via JDBC. Serve the branded light and dark UI with Thymeleaf, CSS, and minimal JavaScript. Keep the web app and worker in one JVM, and execute candidate builds in the separate isolated validator.

## Completing a build prompt

1. Start from the current GitHub `main` and preserve local work. Use the repository's existing `origin`.
2. Run the checks relevant to the stage. Review the staged diff and include only that stage's project files. Keep credentials, local environment files, databases, and private input attachments out of Git.
3. Commit the stage with a descriptive subject such as `Prompt 01 - Document CORAL requirements`. Push to `origin/main` using a normal fast-forward update. If a teammate pushed first, integrate their work, rerun affected checks, and retry.
4. Verify that GitHub's `main` contains the commit. Report the commit link, checks run, and outstanding issues. If a push fails, report the actual blocker and preserve the local commit. If the requested changes are already on `main`, link the existing commit.

GitHub access belongs to the development assistant. CORAL's runtime Gemini client receives scoped fault evidence and source for repair. Keep GitHub write credentials outside the application and its validator.
