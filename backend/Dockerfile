# Multi-stage Dockerfile for Quarkus 4 Native Image (GraalVM 25 / Mandrel) on Render
# Note: Native compilation needs ~4-8 GB RAM. You can also build in GitHub Actions
# and push the runner image for faster/free-tier Render deploys.

FROM ghcr.io/graalvm/native-image-community:25 AS build
WORKDIR /build

COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN chmod +x mvnw && ./mvnw dependency:go-offline -B

ARG NATIVE_BUILD_XMX=4g
COPY src src
RUN ./mvnw package -Dnative -DskipTests -Dquarkus.native.native-image-xmx=${NATIVE_BUILD_XMX} -B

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
