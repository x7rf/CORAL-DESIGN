# syntax=docker/dockerfile:1

# Build stage: compile CORAL with the Maven Wrapper. Run the tests with ./mvnw test (see README).
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline
COPY src/ src/
RUN ./mvnw -B -q -DskipTests package

# Runtime stage: a JRE image running CORAL (web app and worker in one JVM) as a non-root user.
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 10001 coral && mkdir -p /app/data /app/config && chown coral /app/data
# The Docker command line, used only to start the isolated validator containers (D-14).
COPY --from=docker:29-cli /usr/local/bin/docker /usr/local/bin/docker
COPY --from=build /src/target/coral.jar /app/coral.jar
COPY config/coral.yml /app/config/coral.yml
COPY catalogue/ /app/catalogue/
USER coral
ENV CORAL_DATA_DIR=/app/data
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/coral.jar"]
