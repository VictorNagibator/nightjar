# REST API

Everything the pages do, except setting up two-factor authentication, is also available
as JSON under `/api/v1`. The API uses the same session cookie and CSRF token as the browser; see [Security](security.md#authentication).
Scripts can use an [API token](#api-tokens) instead.

The running application describes the API in OpenAPI 3.1 at `/v3/api-docs` and shows
it in Swagger UI at http://localhost:8080/swagger-ui.html, where requests can be tried
out once you are signed in: Swagger UI sends the CSRF header itself. Both are public;
the operations still need a session.

## Endpoints

| Method and path | Action |
|---|---|
| `POST /api/v1/auth/register` | Create an account: `email`, `password` (10 characters to 72 bytes), optionally `timeZone` (IANA, UTC by default). If the server sends email, the account signs in once the address is confirmed through the emailed link |
| `POST /api/v1/auth/login` | Sign in with form fields `email` and `password`, and `code` if the account has [two-factor authentication](security.md#two-factor-authentication): without it the answer is 401 with `codeRequired: true` |
| `POST /api/v1/auth/logout` | Sign out |
| `GET /api/v1/auth/me` | The signed-in user and their time zone |
| `PUT /api/v1/auth/me` | Change the account's settings: `timeZone`, such as `Europe/Berlin` |
| `POST /api/v1/auth/me/password` | Change the password: `currentPassword`, `newPassword`. Ends every session, this one included, and revokes API tokens; session only |
| `POST /api/v1/auth/me/deletion` | Delete the account and everything in it: `password`; session only. See [Deleting an account](security.md#deleting-an-account) |
| `GET /api/v1/auth/tokens` | Your API tokens, without the tokens themselves; session only |
| `POST /api/v1/auth/tokens` | Create an API token: `name`. The response is the only place where the token appears; session only |
| `DELETE /api/v1/auth/tokens/{id}` | Revoke an API token; session only |
| `POST /api/v1/monitors` | Create; only `name` and `url` are required. `expectedText` and `forbiddenText` (up to 200 characters, GET only) must or must not appear in the response |
| `GET /api/v1/monitors?page=0&size=20` | List, newest first |
| `GET /api/v1/monitors/{id}` | Read |
| `PUT /api/v1/monitors/{id}` | Replace all settings; `enabled: false` pauses. Omitted or empty texts are no longer checked |
| `DELETE /api/v1/monitors/{id}` | Delete with its history |
| `GET /api/v1/monitors/{id}/checks?limit=50&before=<time>` | Check history, newest first; pass `nextBefore` as `before` for the next page |
| `GET /api/v1/monitors/{id}/incidents?limit=50&before=<id>` | Incidents, newest first, with their `notes` |
| `POST /api/v1/monitors/{id}/incidents/{incidentId}/notes` | Publish an update on the incident on [status pages](uptime.md#updates-on-incidents): `text`, up to 1000 characters |
| `DELETE /api/v1/monitors/{id}/incidents/{incidentId}/notes/{noteId}` | Delete an update |
| `GET /api/v1/monitors/{id}/uptime` | Uptime over the last 24 hours, 7, 30 and 90 days |
| `GET /api/v1/monitors/{id}/stats?from=<time>&to=<time>` | Hourly uptime, checks and latency (average, p95), up to 90 days; the last 24 hours by default |
| `POST /api/v1/maintenance` | Plan maintenance: `title`, `endsAt`, `monitorIds`, optionally `startsAt` (now by default); see [Maintenance](uptime.md#maintenance) |
| `GET /api/v1/maintenance` | Maintenance running and planned, then the latest past |
| `GET /api/v1/maintenance/{id}` | Read |
| `DELETE /api/v1/maintenance/{id}` | Call off planned maintenance, or end it now if it is running |
| `POST /api/v1/status-pages` | Create a [status page](uptime.md#status-pages): `title`, `slug` and optionally `monitors`, a list of `id` and `showUrl` in the order to show |
| `GET /api/v1/status-pages` | Your status pages with their monitors |
| `GET /api/v1/status-pages/{id}` | Read |
| `PUT /api/v1/status-pages/{id}` | Replace the title, address and monitors |
| `DELETE /api/v1/status-pages/{id}` | Delete; its address stops working |
| `POST /api/v1/telegram/link` | Create a one-time link that connects a Telegram chat |
| `GET /api/v1/telegram` | Whether Telegram is connected |
| `DELETE /api/v1/telegram` | Disconnect Telegram |
| `GET /api/v1/alerts/email` | Whether this server sends email, and whether alerts go to the account's address |
| `PUT /api/v1/alerts/email` | Turn email alerts on or off: `enabled` |
| `GET /api/v1/alerts/webhook` | The webhook's address and secret; 404 if there is none |
| `PUT /api/v1/alerts/webhook` | Set the webhook's address: `url`. A new webhook gets a secret |
| `POST /api/v1/alerts/webhook/secret` | Replace the webhook's secret |
| `POST /api/v1/alerts/webhook/test` | Send a `test` event now and report the answer; once every 10 seconds |
| `DELETE /api/v1/alerts/webhook` | Remove the webhook |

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

## API tokens

A script, a CI job or a deployment tool can use the API without signing in: create a
token on the Account page, or with `POST /api/v1/auth/tokens` while signed in, and send
it in the `Authorization` header. No cookie jar, no CSRF token:

```sh
token=nj_...   # shown once, when it is created
curl -H "Authorization: Bearer $token" http://localhost:8080/api/v1/monitors
curl -H "Authorization: Bearer $token" -H 'Content-Type: application/json' \
  -d '{"name": "Example", "url": "https://example.com"}' \
  http://localhost:8080/api/v1/monitors
```

A token acts as its owner on every endpoint but those of API tokens, the password and account deletion, until it is
revoked. A request with a token that is unknown or revoked gets 401 with
`WWW-Authenticate: Bearer error="invalid_token"`. See
[Security](security.md#api-tokens) for how tokens are kept.
