# Nightjar

Uptime monitoring for websites and APIs, named after a bird that is awake while
everyone else sleeps. Work in progress: monitors can be managed through the REST
API, but are not checked yet.

**Stack:** Java 25, Spring Boot 4.1, PostgreSQL 18, Flyway, Spring Modulith (module
boundary tests), Testcontainers.

## Development

Requires JDK 25 and Docker.

```sh
./mvnw spring-boot:run   # starts PostgreSQL from compose.yaml automatically
./mvnw verify            # tests run against PostgreSQL in Testcontainers
```

Health check: http://localhost:8080/actuator/health

There is no authentication yet. The API therefore works only in the `dev` profile,
which listens on localhost and acts as a single local user. `spring-boot:run`
enables it; without it the application refuses to start.

## API

| Method and path | Action |
|---|---|
| `POST /api/v1/monitors` | Create; only `name` and `url` are required |
| `GET /api/v1/monitors?page=0&size=20` | List, newest first |
| `GET /api/v1/monitors/{id}` | Read |
| `PUT /api/v1/monitors/{id}` | Replace all settings; `enabled: false` pauses |
| `DELETE /api/v1/monitors/{id}` | Delete with its history |

Errors are returned as problem details (RFC 9457).

```sh
curl -H 'Content-Type: application/json' \
  -d '{"name": "Example", "url": "https://example.com"}' \
  http://localhost:8080/api/v1/monitors
```
