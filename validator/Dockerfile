# syntax=docker/dockerfile:1
# The isolated validator (FR-09, D-14, D-21). CORAL starts one short-lived container of this image for each baseline
# and each candidate patch, with no network, no mounts and limited memory, CPU and processes. Everything a run
# needs is inside the image:
#   - PostgreSQL 16, the bank's database version, started inside the container for the regression suite;
#   - a JDK 21 and Maven with every dependency of the bank's build cached, so Maven runs offline;
#   - the trusted harness (validate.sh, ApplyPatch.java) and the bank's release-id.sh.
# Build context: bank/ (for the dependency cache); the harness comes from the "harness" context (validator/).
FROM eclipse-temurin:21-jdk AS jdk

FROM postgres:16
COPY --from=jdk /opt/java/openjdk /opt/java/openjdk
ENV JAVA_HOME=/opt/java/openjdk PATH=/opt/maven/bin:/opt/java/openjdk/bin:/usr/lib/postgresql/16/bin:$PATH
RUN useradd --uid 10003 --create-home --shell /bin/bash validator \
 && mkdir -p /work/input /work/output && chown validator /work/output

# Fill the Maven cache once, while the image is built with network access: the bank's own build and tests
# (its integration test skips itself without a database). Then keep only the cache and Maven itself.
USER validator
WORKDIR /home/validator/warm
COPY --chown=validator .mvn/ .mvn/
COPY --chown=validator mvnw pom.xml ./
COPY --chown=validator src/ src/
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline && ./mvnw -B -q package
USER root
RUN ln -s "$(dirname "$(dirname "$(find /home/validator/.m2/wrapper -path '*/bin/mvn' -type f | head -1)")")" /opt/maven \
 && rm -rf /home/validator/warm
COPY --from=harness validate.sh ApplyPatch.java /opt/validator/
# The bank's release id script (bank/release-id.sh), so a candidate's release gets the id its /version will report.
COPY release-id.sh /opt/validator/release-id.sh
RUN chmod 755 /opt/validator/validate.sh /opt/validator/release-id.sh && chmod 644 /opt/validator/ApplyPatch.java

USER validator
WORKDIR /home/validator
ENTRYPOINT ["/opt/validator/validate.sh"]
