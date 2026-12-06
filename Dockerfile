# syntax=docker/dockerfile:1

# Builds one of the applications, the web application by default:
#   docker build .                            # app
#   docker build --build-arg MODULE=checker . # checker service
ARG MODULE=app

# Builds the jar and splits it into layers: dependencies change less often than the
# application, so a rebuild usually reuses them. The jar runs anywhere, so this stage
# runs on the builder's own platform, also when the image is built for another one.
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk AS build
ARG MODULE
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY check-engine check-engine
COPY app app
COPY checker checker
# Only a pom, but Maven expects every module it lists.
COPY coverage coverage
# Tests need Docker for Testcontainers; run them with ./mvnw verify instead.
RUN --mount=type=cache,target=/root/.m2 ./mvnw -q -B package -DskipTests -pl ${MODULE} -am \
	&& java -Djarmode=tools -jar ${MODULE}/target/nightjar-${MODULE}-*.jar extract --layers --launcher \
		--destination extracted

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 --no-create-home nightjar
WORKDIR /app
COPY --from=build /build/extracted/dependencies/ ./
COPY --from=build /build/extracted/spring-boot-loader/ ./
COPY --from=build /build/extracted/snapshot-dependencies/ ./
COPY --from=build /build/extracted/application/ ./
USER nightjar
# The web application serves 8080, and both serve health and metrics on 8081.
EXPOSE 8080 8081
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
