# REST API

Everything the pages do is also available as JSON under `/api/v1`. The API uses the
same session cookie and CSRF token as the browser; see [Security](security.md#authentication).

The running application describes the API in OpenAPI 3.1 at `/v3/api-docs` and shows
it in Swagger UI at http://localhost:8080/swagger-ui.html, where requests can be tried
out once you are signed in: Swagger UI sends the CSRF header itself. Both are public;
the operations still need a session.

## Endpoints

| Method and path | Action |
|---|---|
| `POST /api/v1/auth/register` | Create an account: `email`, `password` (10 characters to 72 bytes), optionally `timeZone` (IANA, UTC by default). If the server sends email, the account signs in once the address is confirmed through the emailed link |
| `POST /api/v1/auth/login` | Sign in with form fields `email` and `password` |
| `POST /api/v1/auth/logout` | Sign out |
| `GET /api/v1/auth/me` | The signed-in user and their time zone |
| `PUT /api/v1/auth/me` | Change the account's settings: `timeZone`, such as `Europe/Berlin` |
| `POST /api/v1/monitors` | Create; only `name` and `url` are required |
| `GET /api/v1/monitors?page=0&size=20` | List, newest first |
| `GET /api/v1/monitors/{id}` | Read |
| `PUT /api/v1/monitors/{id}` | Replace all settings; `enabled: false` pauses |
| `DELETE /api/v1/monitors/{id}` | Delete with its history |
| `GET /api/v1/monitors/{id}/checks?limit=50&before=<time>` | Check history, newest first; pass `nextBefore` as `before` for the next page |
| `GET /api/v1/monitors/{id}/incidents?limit=50&before=<id>` | Incidents, newest first |
| `GET /api/v1/monitors/{id}/uptime` | Uptime over the last 24 hours, 7, 30 and 90 days |
| `GET /api/v1/monitors/{id}/stats?from=<time>&to=<time>` | Hourly uptime, checks and latency (average, p95), up to 90 days; the last 24 hours by default |
| `POST /api/v1/telegram/link` | Create a one-time link that connects a Telegram chat |
| `GET /api/v1/telegram` | Whether Telegram is connected |
| `DELETE /api/v1/telegram` | Disconnect Telegram |

Errors are returned as problem details (RFC 9457).

## Signing in with curl

With curl, keep the cookies in a jar and copy the token into the header:

```sh
jar=$(mktemp)
xsrf() { awk '$6 == "XSRF-TOKEN" { print $7 }' "$jar"; }
curl -s -c "$jar" -o /dev/null http://localhost:8080/livez

curl -b "$jar" -c "$jar" -H "X-XSRF-TOKEN: $(xsrf)" -H 'Content-Type: application/json' \
  -d '{"email": "me@example.com", "password": "a long passphrase"}' \
  http://localhost:8080/api/v1/auth/register
curl -b "$jar" -c "$jar" -H "X-XSRF-TOKEN: $(xsrf)" \
  -d email=me@example.com -d 'password=a long passphrase' \
  http://localhost:8080/api/v1/auth/login

curl -b "$jar" -c "$jar" -H "X-XSRF-TOKEN: $(xsrf)" -H 'Content-Type: application/json' \
  -d '{"name": "Example", "url": "https://example.com"}' \
  http://localhost:8080/api/v1/monitors
```
