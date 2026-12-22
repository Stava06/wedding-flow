# WeddingFlow backend image (ADR-006, ADR-008): one image for the app and for the one-shot
# `migrate` step (`command: ["migrate"]`, MigrationCommand). Build from backend/:
#   docker build -t weddingflow-app:local backend
# Base images are pinned by tag and digest; bump both together (README "Run the full stack").
# Nothing secret is used at build time: every password and key comes from the environment at run
# time, so no layer holds one.

# ---- build: Maven wrapper (checksum-pinned Maven 3.9.16, D-48) on the Temurin 25 JDK ----
FROM eclipse-temurin:26.0.2.1_1-jdk-noble@sha256:9c0e8eddecccc0d5679b317b0c90fa7103ad25cae33df1c00280675eb681c7f8 AS build
# The wrapper unpacks the Maven zip with unzip (and checks its SHA-256); without unzip it would fetch
# the .tar.gz, whose checksum isn't the pinned one. Build stage only; not in the runtime image.
RUN apt-get update \
 && apt-get install -y --no-install-recommends unzip \
 && rm -rf /var/lib/apt/lists/*
WORKDIR /build
# Plain Dockerfile features only (no BuildKit cache mounts): Colima's Docker CLI may come without
# the buildx plugin, and then Compose uses the classic builder. Layer caching does the same job:
# Maven and the dependencies are fetched in their own layer, which is rebuilt only when pom.xml or
# the wrapper changes. The build-stage ~/.m2 never reaches the runtime image.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN ./mvnw -B -ntp -q dependency:go-offline
COPY src/ src/
# Tests run in CI and locally (`./mvnw verify`), not in the image build.
RUN ./mvnw -B -ntp -DskipTests package \
 && cp target/weddingflow-backend-*.jar app.jar \
 && java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

# ---- runtime: Temurin 25 JRE, non-root, layered (dependencies change less often than our code) ----
FROM eclipse-temurin:26.0.2.1_1-jre-noble@sha256:adfd44c114916dc79fa9a24087fbac34252096edb9892d1c2d9d82db3f8947b3
RUN groupadd --system --gid 10001 weddingflow \
 && useradd --system --uid 10001 --gid weddingflow --no-create-home --home-dir /nonexistent \
      --shell /usr/sbin/nologin weddingflow
WORKDIR /app
COPY --from=build /build/extracted/dependencies/ ./
COPY --from=build /build/extracted/spring-boot-loader/ ./
COPY --from=build /build/extracted/snapshot-dependencies/ ./
COPY --from=build /build/extracted/application/ ./
USER 10001:10001
# Heap from the container's memory limit (ADR-006: about 1.25 GB for the app); fail fast on OOM.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError"
# Logs as ECS JSON on stdout (Spring Boot structured logging; OPERATIONS §7.1), rotated by Docker.
# Set LOGGING_STRUCTURED_FORMAT_CONSOLE= (empty) on a container to read plain text instead.
ENV LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs
# 8080: application (reached through Caddy only); 8081: management/health (D-65), never published.
EXPOSE 8080 8081
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
