# syntax=docker/dockerfile:1

# Build stage: compile the Banking System with its Maven Wrapper. Tests run separately (see README).
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline
COPY src/ src/
RUN ./mvnw -B -q -DskipTests package

# Runtime stage: a JRE image running the bank as a non-root user. Logs go to /var/log/bank (a shared volume).
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 10002 bank && mkdir -p /var/log/bank && chown bank /var/log/bank
COPY --from=build /src/target/bank.jar /app/bank.jar
USER bank
ENV BANK_BIND_ADDRESS=0.0.0.0 BANK_PORT=8000 BANK_LOG_FILE=/var/log/bank/bank.log
EXPOSE 8000
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/bank.jar"]
