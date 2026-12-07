# One image per Maven module: docker compose passes MODULE as a build argument.
# Build stage compiles only the requested module (and what it depends on).
FROM maven:3.9-eclipse-temurin-21 AS build
ARG MODULE
WORKDIR /src
COPY pom.xml .
COPY eureka-server/pom.xml eureka-server/
COPY api-gateway/pom.xml api-gateway/
COPY ingest-core/pom.xml ingest-core/
COPY ingest-static/pom.xml ingest-static/
COPY ingest-dynamic/pom.xml ingest-dynamic/
COPY retrieval-pre/pom.xml retrieval-pre/
COPY retrieval-post/pom.xml retrieval-post/
RUN mvn -q -B -pl ${MODULE} -am dependency:go-offline
COPY . .
RUN mvn -q -B -pl ${MODULE} -am package -DskipTests \
    && cp ${MODULE}/target/${MODULE}-*.jar /app.jar

# Alpine image: busybox wget is used by the compose healthcheck.
FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S app -G app
USER app
COPY --from=build /app.jar /app/app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
