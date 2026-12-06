# Security policy

## Supported versions

Only the latest release gets fixes. Nightjar is a personal project: there are no
backports to older versions.

## Reporting a vulnerability

Please do not open a public issue. Report it privately through
[GitHub](https://github.com/VictorNagibator/nightjar/security/advisories/new)
(**Security** tab, **Report a vulnerability**), with the version or commit, the steps
to reproduce and what an attacker gains.

You can expect an answer within a week. Once a fix is released, the advisory is
published, crediting you unless you prefer otherwise.

## Scope

Of most interest are ways to:

- make a check reach a private, loopback, link-local or other refused address
  (see [SSRF protection](docs/security.md#protection-against-ssrf));
- see or change another user's monitors, results, alerts or status pages;
- get around the CSRF protection, the session handling or the rate limits;
- run script in a page, despite the Content Security Policy.

Out of scope: reports from automated scanners without a demonstrated impact, the
demo credentials in `scripts/demo-data.sql`, and denial of service by volume.
