# syntax=docker/dockerfile:1

# Builds the jar and splits it into layers: dependencies change less often than the
# application, so a rebuild usually reuses them.
FROM eclipse-temurin:25-jdk AS build
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY check-engine check-engine
COPY app app
# Tests need Docker for Testcontainers; run them with ./mvnw verify instead.
RUN --mount=type=cache,target=/root/.m2 ./mvnw -q -B package -DskipTests \
	&& java -Djarmode=tools -jar app/target/nightjar-app-*.jar extract --layers --launcher --destination extracted

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 --no-create-home nightjar
WORKDIR /app
COPY --from=build /build/extracted/dependencies/ ./
COPY --from=build /build/extracted/spring-boot-loader/ ./
COPY --from=build /build/extracted/snapshot-dependencies/ ./
COPY --from=build /build/extracted/application/ ./
USER nightjar
EXPOSE 8080
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
