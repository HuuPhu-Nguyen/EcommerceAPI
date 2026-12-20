# syntax=docker/dockerfile:1.7

FROM eclipse-temurin:21-jdk-jammy@sha256:22f88be5b263ffcbe2e2d70eeea13478a6010736146194f0bfb7f68d91d5bbf1 AS build

WORKDIR /workspace

# Keep the Linux Maven wrapper path on the configured ZIP distribution so
# distributionSha256Sum verifies the same artifact on Windows, CI, and Docker builds.
RUN apt-get update \
    && apt-get install -y --no-install-recommends unzip=6.0-26ubuntu3.2 \
    && rm -rf /var/lib/apt/lists/*

COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B -ntp -DskipTests dependency:go-offline

COPY config config
COPY src src
RUN ./mvnw -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre-jammy@sha256:c49679030e6d840bd2ec87f6f0fe4bef44f788db4b80128c2b09f71563aa1a7f

RUN groupadd --system ecommerce \
    && useradd --system --gid ecommerce --home-dir /app --shell /usr/sbin/nologin ecommerce

WORKDIR /app

COPY --from=build /workspace/target/ecommerce-api-0.0.1-SNAPSHOT.jar /app/app.jar

USER ecommerce

EXPOSE 8080

ENV JAVA_OPTS=""
ENV SPRING_PROFILES_ACTIVE=prod
ENV APP_ENVIRONMENT=prod
ENV APP_CONTAINERIZED=true
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
