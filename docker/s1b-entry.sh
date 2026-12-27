#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

case "${1:-}" in
    direct|gateway) mode=$1 ;;
    *) echo "Usage: $0 direct|gateway" >&2; exit 2 ;;
esac

# Keep the same project and services on both sides of the switch.
base=${COMPOSE_FILE:-docker-compose.yml}
switch_entry() {
    local files=$base upstream=http://api:9999
    if [[ $1 == gateway ]]; then
        files+=:docker-compose.argusgate.yml
        upstream=http://argusgate:8080/api
    fi
    export COMPOSE_FILE=$files
    docker compose config --quiet || return 1
    docker compose run --no-deps --rm -T gateway sh -ec '
        nginx -t
        wget -q -T 5 -O /dev/null "$1/model/llms"
    ' check "$upstream" || return 1
    docker compose up -d --no-deps gateway || return 1
    for attempt in {1..10}; do
        if docker compose exec -T gateway wget -q -T 3 -O /dev/null http://127.0.0.1/api/model/llms; then
            return 0
        fi
        sleep 1
    done
    return 1
}

if ! switch_entry "$mode"; then
    if [[ $mode == gateway ]]; then
        echo "Gateway check failed, restoring direct mode" >&2
        switch_entry direct
    fi
    exit 1
fi
echo "mode=$mode elapsed=${SECONDS}s"
