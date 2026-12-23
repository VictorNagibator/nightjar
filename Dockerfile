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
# Maven itself comes first, in a layer of its own that the build cache keeps. The wrapper
# does not retry, and Maven Central sometimes turns a download away (429). It must stay
# out of /root/.m2, which the cache mount below would hide.
ENV MAVEN_USER_HOME=/opt/maven
COPY .mvn .mvn
COPY mvnw ./
RUN for delay in 5 15 30 60; do \
		./mvnw --version && exit 0; \
		echo "Maven could not be downloaded, next attempt in $delay s" >&2; \
		sleep "$delay"; \
	done; \
	./mvnw --version
COPY pom.xml ./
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
