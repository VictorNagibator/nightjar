# Nightjar

Uptime monitoring for websites and APIs, named after a bird that is awake while
everyone else sleeps. Work in progress: the project skeleton
and database schema are in place.

**Stack:** Java 25, Spring Boot 4.1, PostgreSQL 18, Flyway, Testcontainers.

## Development

Requires JDK 25 and Docker.

```sh
./mvnw spring-boot:run   # starts PostgreSQL from compose.yaml automatically
./mvnw verify            # tests run against PostgreSQL in Testcontainers
```

Health check: http://localhost:8080/actuator/health
