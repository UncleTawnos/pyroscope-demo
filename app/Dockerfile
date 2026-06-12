# ---- build stage ----
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml .
# Cache dependencies
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B clean package

# ---- run stage ----
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /build/target/profile-demo.jar ./profile-demo.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/profile-demo.jar"]
