FROM --platform=$BUILDPLATFORM eclipse-temurin:17-jdk-jammy AS build
WORKDIR /build
COPY gradle/ gradle/
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY src/ src/
RUN chmod +x gradlew && ./gradlew --no-daemon test installDist

FROM eclipse-temurin:17-jre-jammy
WORKDIR /app
RUN mkdir -p /data && chown 10001:10001 /data
COPY --from=build /build/build/install/app-delivery/ ./
COPY --chmod=755 src/main/docker/probe.sh /app/probe.sh
USER 10001:10001
ENV DATA_DIR=/data
EXPOSE 8080
ENTRYPOINT ["/app/bin/app-delivery"]
