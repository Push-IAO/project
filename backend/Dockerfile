# syntax=docker/dockerfile:1
# Multi-stage Dockerfile for Quarkus 4 Native Image (Mandrel 25 on UBI 10)
# Note: Native compilation needs ~6-8 GB RAM for low GC overhead (or 4g minimum).

FROM quay.io/quarkus/ubi10-quarkus-mandrel-builder-image:jdk-25 AS build
USER root
WORKDIR /build
ENV LC_ALL=C

# Ensure unzip is installed so mvnw fetches apache-maven-*-bin.zip matching distributionSha256Sum
RUN if ! command -v unzip >/dev/null; then \
        (command -v microdnf >/dev/null && microdnf install -y unzip && microdnf clean all) \
        || (command -v dnf >/dev/null && dnf install -y unzip && dnf clean all); \
    fi

COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN --mount=type=cache,target=/root/.m2 \
    chmod +x mvnw && ./mvnw dependency:go-offline -B

ARG NATIVE_BUILD_XMX=4g
ARG NATIVE_OPT_LEVEL=-O2
COPY src src
RUN --mount=type=cache,target=/root/.m2 \
    NATIVE_OPT_LEVEL=${NATIVE_OPT_LEVEL} \
    ./mvnw package -Dnative -DskipTests -Dquarkus.native.native-image-xmx=${NATIVE_BUILD_XMX} -B

FROM quay.io/quarkus/ubi10-quarkus-micro-image:2.0
WORKDIR /work/
RUN chown 1001 /work \
    && chmod "g+rwX" /work \
    && chown 1001:root /work
COPY --from=build --chown=1001:root --chmod=0755 /build/target/*-runner /work/application

ENV QUARKUS_HTTP_HOST=0.0.0.0
EXPOSE 8080
USER 1001

ENTRYPOINT ["./application", "-Dquarkus.http.host=0.0.0.0", "-Dio.netty.maxDirectMemory=67108864"]
