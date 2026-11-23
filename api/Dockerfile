# ---- Stage 1: build the jar ----
# A jar runs on any platform, so build it once, natively ($BUILDPLATFORM),
# even when the final image is for a different platform.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk AS build
WORKDIR /app

# Copy only what Maven needs to download dependencies first.
# This layer is cached, so dependencies are re-downloaded only when pom.xml changes.
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN chmod +x mvnw && ./mvnw -q -B dependency:go-offline

# Then copy the code and build. Tests run outside Docker.
COPY src src
RUN ./mvnw -q -B package -DskipTests && cp target/*.jar app.jar

# ---- Stage 2: run it, with only a JRE and the jar ----
FROM eclipse-temurin:21-jre
WORKDIR /app

# Don't run the app as root inside the container.
RUN useradd --system --no-create-home switchly
USER switchly

COPY --from=build /app/app.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
