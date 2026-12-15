# Alerts

When a monitor goes down, and when it recovers, its owner hears about it on every
channel they turned on, on the Alerts page or through the [API](api.md):

- **Telegram:** a message in the user's chat with the bot. The server needs a bot
  token; see [Running Nightjar](operations.md#telegram).
- **Email:** to the account's address. Offered when the server sends email; see
  [Running Nightjar](operations.md#email).
- **Webhook:** a signed JSON request to an address the user chooses, for a relay to
  Slack or Discord, or for their own service.

## Delivery

Alerts are written to an outbox in the transaction that opens or ends the incident,
one row per channel, and sent from there
([ADR 2](decisions/0002-send-alerts-through-an-outbox.md)).

- Delivery is **at least once**: an instance that dies between sending and noting it
  down sends again. Webhook receivers can drop repeats by `X-Nightjar-Delivery`.
- On each channel, a recovery never overtakes the outage it ends. Channels do not wait
  for each other: a slow webhook does not hold up Telegram.
- Failures are retried with backoff (5 s, 10 s, 20 s, and so on, up to 10 minutes), and
  given up after a day, when the alert would only confuse.
- When Telegram or the mail server is in trouble, the whole channel waits. When one
  webhook fails, only its own alerts wait: the receiver's trouble is not everyone's.
- Answers that trying again cannot change end delivery at once: a Telegram user who
  blocked the bot, a webhook that answers 4xx (but 408 and 429, which are retried), or
  a webhook at a private address.
- A user who turns a channel on gets the alerts of later incidents, not old ones. One
  who turns it off, or removes the webhook, gets no queued alerts either.

## Webhooks

A webhook gets a `POST` with a JSON body for each alert, within 10 seconds or it is
retried. Redirects are not followed, and the response body is ignored: any `2xx`
answer means delivered.

```http
POST /hooks/nightjar HTTP/1.1
Content-Type: application/json; charset=UTF-8
User-Agent: Nightjar
X-Nightjar-Event: monitor.down
X-Nightjar-Delivery: 1842
X-Nightjar-Timestamp: 1767225600
X-Nightjar-Signature: sha256=5d41c0c4a0b8...

{
  "event": "monitor.down",
  "incidentId": 317,
  "monitor": { "id": 4, "name": "Shop", "url": "https://shop.example.com" },
  "startedAt": "2026-01-01T00:00:00Z",
  "cause": "Connection failed",
  "text": "Shop is down\nhttps://shop.example.com\nReason: Connection failed\nSince: 2026-01-01 00:00:00 (UTC)"
}
```

| Event | Fields besides `event`, `incidentId`, `monitor` and `text` |
| --- | --- |
| `monitor.down` | `startedAt`, the first failure; `cause` |
| `monitor.recovered` | `startedAt`, `resolvedAt`, `downtimeSeconds` |
| `test` | none; sent from the Alerts page or `POST /api/v1/alerts/webhook/test`, at most every 10 seconds, without `incidentId` or `monitor` |

`text` is the alert as Telegram and email show it, ready to pass on. Times are UTC;
the `text` shows them in the owner's time zone. Receivers should ignore fields they do
not know: new ones may come.

### Checking the signature

Each webhook has a secret, `njwh_` and 43 more characters, shown on the Alerts page. The
signature is HMAC-SHA256, keyed with the secret, of the timestamp header, a dot and the
raw body. To trust a request, compute it, compare in constant time, and refuse old
timestamps, so that a recorded request cannot be replayed later:

```python
import hashlib, hmac, time

def verify(secret: str, headers, body: bytes, tolerance=300) -> bool:
    timestamp = headers["X-Nightjar-Timestamp"]
    if abs(time.time() - int(timestamp)) > tolerance:
        return False
    expected = "sha256=" + hmac.new(secret.encode(), timestamp.encode() + b"." + body,
                                    hashlib.sha256).hexdigest()
    return hmac.compare_digest(expected, headers["X-Nightjar-Signature"])
```

"New secret" replaces it at once; requests still being retried are signed with the new
one.

### Which addresses

A webhook is an address a user chooses, like a monitored site, and gets the same
[SSRF protection](security.md#protection-against-ssrf): private, loopback, link-local
and other special addresses are refused when connecting, whatever the name resolves
to, and at most 2 connections go to one address at a time. The networks in
`nightjar.checker.allowed-networks` are allowed for webhooks too. Webhooks are sent by
the web application, not by the checkers; [ADR 5](decisions/0005-send-webhooks-from-the-application.md)
explains why.
