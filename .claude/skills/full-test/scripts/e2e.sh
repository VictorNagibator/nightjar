#!/usr/bin/env bash
# The stand for end-to-end tests, and the walk through it in a browser.
#
#   e2e.sh up            build the images from this checkout and start the stand
#   e2e.sh walk [args]   drive it in Chromium; needs "up" first. See walk.mjs for args
#   e2e.sh logs          what the application and the checker logged, problems only
#   e2e.sh compose ...   any docker compose command on the stand, such as "ps"
#   e2e.sh down          stop it and delete its data
#
# Nothing here touches the compose project "nightjar", which holds development data.
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
root=$(cd "$here/../../../.." && pwd)
cache=${XDG_CACHE_HOME:-$HOME/.cache}/nightjar-e2e

# Its own image tag too, so that a local "latest" stays what it was.
export NIGHTJAR_VERSION=e2e
compose() {
	docker compose -p nightjar-e2e --project-directory "$root" \
		-f "$root/compose.yaml" -f "$here/../compose.e2e.yaml" --profile app "$@"
}

case ${1:-} in
	up)
		docker info > /dev/null 2>&1 || { echo "Docker is not running." >&2; exit 1; }
		compose up -d --build --remove-orphans
		echo "Waiting for the application"
		for _ in $(seq 90); do
			if curl -sf -o /dev/null http://localhost:18080/readyz; then
				echo "Ready: http://localhost:18080 (app), http://localhost:18025 (mail)"
				exit 0
			fi
			sleep 2
		done
		compose logs --tail 60 app >&2
		echo "The application did not become ready." >&2
		exit 1
		;;
	walk)
		shift
		# The version that BrowserTests uses, so that both share one downloaded browser.
		version=$(sed -n 's:.*<playwright.version>\(.*\)</playwright.version>.*:\1:p' "$root/pom.xml")
		if [[ ! -d $cache/$version/node_modules/playwright ]]; then
			mkdir -p "$cache/$version"
			npm install --silent --no-audit --no-fund --prefix "$cache/$version" "playwright@$version"
		fi
		"$cache/$version/node_modules/.bin/playwright" install --only-shell chromium
		PLAYWRIGHT_HOME=$cache/$version exec node "$here/walk.mjs" "$@"
		;;
	logs)
		# Read first: a stand that is down must not look like one with clean logs.
		output=$(compose logs --no-color app checker)
		[[ -n $output ]] || { echo "No logs at all: is the stand up?" >&2; exit 1; }
		grep -E ' (WARN|ERROR) |Exception' <<< "$output" || echo "No warnings or errors."
		;;
	compose)
		shift
		compose "$@"
		;;
	down)
		compose down --volumes --remove-orphans
		;;
	*)
		sed -n '2,11s/^# \{0,1\}//p' "${BASH_SOURCE[0]}" >&2
		exit 2
		;;
esac
