# syntax=docker/dockerfile:1

# Build stage: compile the Banking System with its Maven Wrapper. Tests run separately (see README).
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw mvnw.cmd pom.xml ./
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline
COPY src/ src/
RUN ./mvnw -B -q -DskipTests package
# The release id of exactly these build inputs (D-11), reported on /version. CORAL computes the same id.
COPY release-id.sh /usr/local/bin/release-id.sh
RUN bash /usr/local/bin/release-id.sh /src > /src/RELEASE && cat /src/RELEASE

# Runtime stage: a JRE image running the bank as a non-root user. Logs go to /var/log/bank (a shared volume).
# CORAL deploys a validated release by replacing /app/bank.jar and /app/RELEASE in the container (D-11); the data
# lives in the separate bank-db service, so it is not touched.
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 10002 bank && mkdir -p /var/log/bank && chown bank /var/log/bank
COPY --from=build /src/target/bank.jar /app/bank.jar
COPY --from=build /src/RELEASE /app/RELEASE
USER bank
ENV BANK_BIND_ADDRESS=0.0.0.0 BANK_PORT=8000 BANK_LOG_FILE=/var/log/bank/bank.log
EXPOSE 8000
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/bank.jar"]
