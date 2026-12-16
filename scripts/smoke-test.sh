#!/usr/bin/env bash
# Drives a running system the way a new user would, to prove that it starts and that
# its parts work together:
#
#   docker compose --profile app up -d --build
#   scripts/smoke-test.sh
#
# It waits for the application, registers an account, confirms it with the link
# that Mailpit caught, signs in, adds a monitor and waits until the checker has
# checked it through Kafka. The monitor checks a public address, so this needs the
# internet; set SMOKE_TARGET to check another one.
# Needs curl and python3.
set -euo pipefail

base=${NIGHTJAR_URL:-http://localhost:8080}
mailpit=${MAILPIT_URL:-http://localhost:8025}
target=${SMOKE_TARGET:-https://example.com}
email="smoke-$(date +%s)-$RANDOM@example.com"
password="smoke test passphrase"

jar=$(mktemp)
trap 'rm -f "$jar"' EXIT

step() { printf '\n== %s\n' "$*"; }
fail() { printf 'FAILED: %s\n' "$*" >&2; exit 1; }
json() { python3 -c "import json, re, sys; data = json.load(sys.stdin); print($1)"; }
xsrf() { awk '$6 == "XSRF-TOKEN" { print $7 }' "$jar"; }
# A request in the signed-in session, with the CSRF header; fails on an error status.
call() { curl -sS --fail-with-body -b "$jar" -c "$jar" -H "X-XSRF-TOKEN: $(xsrf)" "$@"; }

# Polls until the command succeeds, at most $1 seconds.
wait_for() {
	local seconds=$1; shift
	local deadline=$((SECONDS + seconds))
	until "$@"; do
		((SECONDS < deadline)) || return 1
		sleep 2
	done
}

step "Waiting for $base/readyz"
wait_for 180 curl -sf -o /dev/null "$base/readyz" || fail "the application did not become ready"
curl -sS -c "$jar" -o /dev/null "$base/livez"

step "Registering $email"
call -H 'Content-Type: application/json' \
	-d "{\"email\": \"$email\", \"password\": \"$password\"}" "$base/api/v1/auth/register"
echo

step "Confirming the address with the emailed link"
find_message() {
	message=$(curl -sf "$mailpit/api/v1/search?query=to:$email" | json 'data["messages"][0]["ID"] if data["messages"] else ""')
	[[ -n $message ]]
}
wait_for 60 find_message || fail "no email reached Mailpit"
token=$(curl -sf "$mailpit/api/v1/message/$message" \
	| json 're.search(r"[?&]token=([\w-]+)", data["Text"]).group(1)') || fail "no link in the email"
call -o /dev/null -d "token=$token" "$base/verify-email"

step "Signing in"
call -o /dev/null -d "email=$email" -d "password=$password" "$base/api/v1/auth/login"
call "$base/api/v1/auth/me"
echo

step "Adding a monitor for $target"
monitor=$(call -H 'Content-Type: application/json' \
	-d "{\"name\": \"Smoke test\", \"url\": \"$target\"}" "$base/api/v1/monitors" | json 'data["id"]')
echo "monitor $monitor"

step "Waiting for its first check"
first_check() {
	check=$(call "$base/api/v1/monitors/$monitor/checks?limit=1" \
		| json 'json.dumps(data["checks"][0]) if data["checks"] else ""')
	[[ -n $check ]]
}
wait_for 120 first_check || fail "the monitor was never checked"
echo "$check"

step "Passed"
