# Security

How users sign in, why checks cannot be turned against our own network, and the limits
that keep one account from overloading anyone.

## Authentication

- The pages use sessions, not tokens: the browser holds only the `SESSION` cookie, `HttpOnly` and
  `SameSite=Lax`. Sessions are kept in PostgreSQL, so they survive restarts and every
  instance sees them. The session id changes on login.
- Every response without an `XSRF-TOKEN` cookie sets one. Unsafe requests must send
  its value in the `X-XSRF-TOKEN` header. The token changes on login.
- Passwords are hashed with BCrypt. A wrong password and an unknown email get the same
  answer, which takes about as long.

The [API page](api.md#signing-in-with-curl) shows these steps with curl.

## API tokens

Scripts use the API with personal tokens instead of a session; see
[REST API](api.md#api-tokens).

- A token is `nj_` and 256 random bits. The prefix lets secret scanners and people
  recognise a leaked one. Only its SHA-256 hash is stored, along with its last four
  characters to tell tokens apart; the user sees the whole token once, when it is made.
- Requests with a token go through their own filter chain: no session is created or
  read, and no CSRF token is asked for, because a browser never adds the
  `Authorization` header by itself. A token is honoured on `/api/**` only; pages need
  a session.
- A token cannot list, create or revoke tokens, so a stolen one cannot make itself a
  successor that outlives its revocation. That takes signing in.
- Changing the password revokes every token, as it ends every session: whoever knew
  the old password may have made one.
- At most 10 tokens per account. The time of last use is recorded to the minute, so
  that a request does not write to the database each time.

## Two-factor authentication

Users can turn it on on the Account page. Signing in then takes a code from an
authenticator app (TOTP, RFC 6238: six digits, every 30 seconds) besides the password.

- The code goes in the same request as the email and password, so that nobody is ever
  half signed in. The server asks for it only after the password matched.
- A code works once, and one step early or late, for clocks that are off. A wrong one
  counts as a failed login, with the same [limits](#limits). Wrong codes are also counted
  per account, 5 in 15 minutes, and resetting the password does not lift that limit:
  otherwise whoever holds the mailbox could go on guessing.
- Turning it on gives ten recovery codes of 80 random bits, each good for one sign-in
  without the app. Only their hashes are stored. The Account page makes new ones, which
  takes the password and voids the old.
- Turning it on ends the user's other sessions, since someone who stole the password may
  be signed in already. API tokens stay, and the page says to check them.
- Turning it on or off and making recovery codes take the password: with a stolen session alone, someone could
  otherwise lock the owner out. For the same reason the key is shown only right after the
  password, not again after a wrong code, and wrong codes in a setup count towards the
  limit per account. A setup not finished within 15 minutes expires.
- Resetting the password leaves it on. Someone who lost both the app and the recovery
  codes needs the operator, who can turn it off in the database once sure who is asking:
  `DELETE FROM two_factor WHERE user_id = …`.
- The app's secret is stored in the clear, since computing the codes takes the secret
  itself. It protects against stolen passwords, not against a stolen database.
- API tokens work without a code. Making one takes a session, and so the code.
- The QR code is drawn by the application; the secret goes to no other service.

## Changing the password

Users change it on the Account page or through the [API](api.md), with or without a mail
server. It takes the current password, not only a session, and wrong ones count as failed
logins, with the same [limits](#limits). The new one ends every session, revokes every
API token, and voids a reset link sent before. An API token cannot do it.

## Email confirmation and password reset

On when the server can send email (`spring.mail.host`, see
[Running Nightjar](operations.md#email)); without it, accounts are usable at once and
passwords cannot be reset.

- A new account must confirm its address before it can sign in. The answer that says
  so comes only after the password matched, so it reveals nothing to a guesser.
- Links carry a random 256-bit token, of which only a SHA-256 hash is stored. A link
  works once: a confirmation for 24 hours, a password reset for one.
- A link opens a page with a button rather than acting at once: mail scanners open
  links, but do not press buttons.
- Asking for a link answers the same whether or not the address has an account, and
  sends nothing to an unknown one. The account is looked up and the email sent after
  the answer, so that its timing does not tell either. Registration, by contrast,
  answers 409 for a taken address; its rate limit slows down anyone collecting them.
  One address gets at most one email of a kind every
  two minutes, and one client network may ask 5 times an hour, like registrations.
- Links point to `nightjar.mail.base-url`, never to the host the request named: that
  header is the attacker's to choose, and would send the token to their server.
- A new password signs the account out of every session, revokes its API tokens, and
  confirms the address,
  since the link arrived there.
- Accounts made before confirmation existed count as confirmed.

## Deleting an account

Users delete their account on the Account page or through the [API](api.md).

- It takes the password, not only a session. Wrong ones count as failed logins, with the
  same [limits](#limits). An API token cannot do it.
- The account goes with everything in it, in one transaction: monitors, their checks,
  statistics and incidents, maintenance, status pages, alert settings, alerts waiting to
  be sent, and API tokens. Every session ends; one that a login under way stores just
  after is refused, as each request checks that the account of its session still exists.
- A status page may still be served from a cache for a minute, or for as long as a proxy
  in front keeps it.
- Nothing is kept back, and nothing can be restored, except from your own backups of the
  database.

## Protection against SSRF

Anyone can make the checker send requests, so it must not reach what lies behind it:
the database, the cloud metadata service at `169.254.169.254`, other internal hosts.

- The address is checked when the socket connects, after the DNS lookup. This covers
  IP literals, names that resolve to private addresses, every redirect, and DNS
  rebinding: the connection goes to exactly the address that was checked.
- IPv4: every special-purpose block that is not globally reachable is refused
  (RFC 6890): private, loopback, link-local, carrier-grade NAT, multicast, reserved.
- IPv6: only global unicast (`2000::/3`) is allowed, minus Teredo, 6to4 and
  documentation ranges. This also refuses IPv4-mapped and NAT64 forms of private
  addresses. Sites reachable only through NAT64 cannot be monitored.
- Such a check fails with `FORBIDDEN_ADDRESS`, without a connection attempt.

A self-hosted instance may need to watch its own intranet: list the networks in
`nightjar.checker.allowed-networks`, for example `10.1.0.0/16`.

## Limits

- A user may have up to 50 monitors (`nightjar.monitors.max-per-user`). With the
  minimum interval of a minute, this also bounds how many requests one account can
  make the checker send.
- An instance opens at most 10 connections to one IP address at a time
  (`nightjar.checker.max-connections-per-address`), so many monitors cannot become
  a flood against one server. It counts addresses, not host names, which wildcard DNS
  makes free to multiply. Further checks wait, and the wait does not count towards
  their timeout, so that one user's slow monitors on a shared address, such as a
  CDN's, cannot make other users' sites time out. A check that cannot get its whole
  timeout within twice the timeout is dropped without a result: that time shows as
  not watched rather than as an outage.
- Logins: after 5 failures for one email, or 20 from one client address (an IPv6
  /64 counts as one), logins are refused with 429 and `Retry-After` for the rest of
  15 minutes, even with the right password (`nightjar.login.*`). The counts are kept
  in PostgreSQL, shared by every instance, and only as hashes. Each attempt is counted
  before its password is checked, so concurrent attempts cannot slip past the limit.
  The price of the per-email limit is that anyone can keep an account locked out by
  guessing at its email; its owner can still get in by resetting the password, which
  lifts the lockout. Behind a reverse proxy,
  set `server.forward-headers-strategy` so that the client's address is seen rather
  than the proxy's.
- Registrations: 5 attempts per client address an hour (`nightjar.registration.*`),
  counted the same way and answered with 429 and `Retry-After` beyond that. Every
  valid attempt counts, including one with a taken email, since its answer reveals that
  the account exists.
