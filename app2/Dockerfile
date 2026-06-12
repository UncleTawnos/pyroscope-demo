# ---- build stage ----
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -q -B dependency:go-offline || true
COPY src ./src
RUN mvn -q -B clean package

# ---- run stage ----
FROM eclipse-temurin:17-jre
WORKDIR /app

# Download the Pyroscope Java agent (used as a -javaagent, not a code dependency).
ARG PYROSCOPE_AGENT_VERSION=2.1.2
ADD https://repo1.maven.org/maven2/io/pyroscope/agent/${PYROSCOPE_AGENT_VERSION}/agent-${PYROSCOPE_AGENT_VERSION}.jar /opt/pyroscope.jar

COPY --from=build /build/target/profile-demo-app2.jar ./profile-demo-app2.jar
EXPOSE 8080

# Profiling is injected here via -javaagent. The agent reads PYROSCOPE_* env vars
# (set in docker-compose.yml) at startup.
ENTRYPOINT ["java", "-javaagent:/opt/pyroscope.jar", "-jar", "/app/profile-demo-app2.jar"]
