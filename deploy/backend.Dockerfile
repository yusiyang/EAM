FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY src ./src
RUN --mount=type=cache,target=/root/.m2/repository mvn -B -DskipTests package && find target -maxdepth 1 -type f -name '*.jar' -exec cp {} /application.jar \;

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S eam && adduser -S -G eam eam && mkdir -p /data/attachments && chown -R eam:eam /data
WORKDIR /app
COPY --from=build --chown=eam:eam /application.jar ./application.jar
USER eam
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/application.jar"]
