# CORAL

CORAL is an AI-powered self-healing system for a synthetic Banking System. It detects software faults, asks Google Gemini for a diagnosis and a patch, validates the patch in an isolated validator, and deploys it under operator control.

It is a graduation project built by a team of three.

**Team requirement: the backend is Java.**
- Java 21, Spring Boot MVC, Spring Security, the Maven Wrapper, and SQLite through Spring JDBC.
- Thymeleaf pages with CSS and minimal JavaScript.
- The web app and the background worker run in one JVM.

## Status

| Stage | What exists |
|---|---|
| Prompt 01 | Requirements, traceability and decisions in [`docs/`](docs/) |
| Prompt 02 | Branded operator design: [`docs/design.md`](docs/design.md) and [`docs/design-preview.html`](docs/design-preview.html) |
| **Prompt 03** | **This build.** It has two parts:<br>• *Operator side:* sign-in, sign-out, and the branded dashboard shell (Overview, Repair cycles, Cycle history).<br>• *Repair lifecycle:* status rules, an audit trail, append-only patch and deployment records, approval and rejection, deployment pause and queue, and persistent background work. |
| Later | The detector (health checks and log evidence), the Gemini client, the isolated validator, deployment and rollback |

Until the detector exists, the dashboard honestly shows **"Awaiting first check"** and **"No repair cycles yet"**.

## Start CORAL

You need **Docker Desktop**, or another Docker Engine with Compose v2.24 or later. The build downloads Maven, the Java dependencies and the `eclipse-temurin` images on the first run.

```bash
docker compose up --build
```

Then open **http://localhost:8080**.

Stopping and restarting:
- Stop CORAL with `Ctrl+C`, or with `docker compose down` if you started it with `-d`.
- Data lives in the `coral-data` Docker volume, so it survives `docker compose down` and restarts.
- Only `docker compose down -v` deletes it.

## First sign-in

CORAL has no default account. You create the first operator from credentials you supply locally.

1. Copy the example file:

   ```bash
   cp .env.example .env
   ```

2. Fill in both values in `.env`. The username uses 3–32 lowercase letters, digits, `.`, `_` or `-`. The password must be at least 12 characters.

   ```
   CORAL_FIRST_OPERATOR_USERNAME=your.name
   CORAL_FIRST_OPERATOR_PASSWORD=choose-a-long-passphrase
   ```

   `.env` is listed in `.gitignore`. **Never commit it.**
3. Start CORAL with `docker compose up --build`. The log confirms `Created the first operator 'your.name'`.
4. Open http://localhost:8080 and sign in with those credentials. You land on the Overview.
5. Delete the `CORAL_FIRST_OPERATOR_PASSWORD` line from `.env`.

**How the credentials are used**
- They are read only while the database has no operators. Once an operator exists, they are ignored and never overwrite an existing account.
- Passwords are stored only as salted BCrypt hashes.
- If `.env` is missing or empty and there are no operators, CORAL starts and logs how to create one.

**Starting over.** To start again with a fresh database, run `docker compose down -v`, then repeat from step 2.

## Settings

The four FR-29 settings are in [`config/coral.yml`](config/coral.yml). Compose mounts the file read-only, so edit it and restart; no rebuild is needed.

| Setting | Default | Allowed |
|---|---|---|
| `health-check-interval` | `10s` | 1s – 10m |
| `attempt-limit` | `3` | 1 – 10 |
| `stage-time-limit` | `5m` | 10s – 1h |
| `observation-period` | `2m` | from one health-check interval to 1h |

- **Units.** Durations take a unit: `s`, `m` or `h`. A bare number means seconds.
- **Checks.** CORAL checks every value at startup. A missing or out-of-range value stops startup with a message such as `coral.attempt-limit must be between 1 and 10 (was 0)`.
- **Time zone.** `display-time-zone` (default `Asia/Riyadh`) sets the time zone used on the dashboard.

## Develop and test

You need a JDK 21. The Maven Wrapper downloads the right Maven version.

```bash
./mvnw test             # all unit, integration and web tests
./mvnw spring-boot:run  # run without Docker; data goes to ./data/coral.db
```

The checks run for each stage, and their results, are listed in [`docs/traceability.md`](docs/traceability.md#checks-run).

When you run without Docker, set the first-operator values as environment variables:

```bash
CORAL_FIRST_OPERATOR_USERNAME=... CORAL_FIRST_OPERATOR_PASSWORD=... ./mvnw spring-boot:run
```

## Layout

```
config/coral.yml                      FR-29 settings
src/main/java/coral/
  config/      settings (CoralProperties), security, scheduling
  auth/        operators, BCrypt hashing, first-operator bootstrap
  audit/       append-only audit log
  lifecycle/   FR-21/FR-22 rules in LifecycleService, cycles, status history, approvals
  worker/      persistent work queue and the background worker
  repair/      append-only patch records
  deployment/  append-only deployment events, pause and resume
  detection/   health observations (the detector arrives later)
  web/         Thymeleaf controllers
src/main/resources/schema.sql         SQLite schema with append-only triggers
src/main/resources/templates, static  pages, CSS, icons (from docs/design-preview.html)
docs/                                 requirements, traceability, decisions, design
```

## Security notes

- **Sign-in.** Session-based, with CSRF protection on every form, including sign-out. A request with a wrong CSRF token gets 403. A request with no token is treated as an ended session and sent back to sign-in (Spring Security's default).
- **Access.** Every page except sign-in redirects to `/login` until you sign in.
- **Audit records.** Saved patch, deployment, review, status-change and audit records reject `UPDATE` and `DELETE` in the database itself.
- **What stays out of Git** (see `.gitignore`):
  - `.env`, which holds credentials;
  - `data/` and `*.db` files, which hold local databases;
  - `target/`, the build output.
