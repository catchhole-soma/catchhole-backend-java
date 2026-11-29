#!/usr/bin/env bash
# Invoked over SSM on one API host. stdout only carries immutable image references.
set -euo pipefail
umask 077
cd "${DEPLOY_PATH:-/opt/catchhole}"
mode=${1:?expected inspect, prepare or switch}
image=${2:-}
test -f api.env && test ! -L api.env
test ! -L .api-deploy.lock
exec 9>>.api-deploy.lock
flock -w 300 9
compose=(docker compose --env-file api.env -f compose.api.prod.yml -f compose.api.shared-redis.yml -f compose.api.alb.yml)
if [[ -f compose.api.secondary.yml ]]; then
    compose+=(-f compose.api.secondary.yml)
fi
"${compose[@]}" config --quiet
container=$("${compose[@]}" ps --all --quiet backend)
test -n "$container"

digest_for() {
    local digest
    while IFS= read -r digest; do
        if [[ $digest =~ ^ghcr\.io/catchhole-soma/catchhole-backend-java@sha256:[a-f0-9]{64}$ ]]; then
            printf '%s\n' "$digest"
            return 0
        fi
    done < <(docker image inspect --format '{{range .RepoDigests}}{{println .}}{{end}}' "$1")
    return 1
}

# N predates /readyz. Its first rollout and rollback use full health plus an authenticated work read.
baseline_digest='ghcr.io/catchhole-soma/catchhole-backend-java@sha256:2d95a8c23f160cb05ef99ff9a26cd5fd2b1cdafeba824af322f17e1d9a321178'
probe() {
    if [[ $1 != "$baseline_digest" ]]; then
        curl --noproxy '*' -fsS --max-time 4 http://127.0.0.1:8080/readyz -o /dev/null || return 1
    fi
    curl --noproxy '*' -fsS --max-time 5 http://127.0.0.1:8080/actuator/health -o /dev/null &&
        "$PWD/bin/probe-rolling-work"
}

case "$mode" in
    inspect)
        running=$(digest_for "$(docker inspect --format '{{.Image}}' "$container")")
        probe "$running"
        printf '%s\n' "$running"
        ;;
    previous)
        test -f .rolling-previous && test ! -L .rolling-previous
        digest_for "$(cat .rolling-previous)"
        ;;
    checkpoint)
        previous=$(digest_for "$(docker inspect --format '{{.Image}}' "$container")")
        next=$(mktemp ./.rolling-previous.XXXXXX)
        printf '%s\n' "$previous" > "$next"
        mv -f -- "$next" .rolling-previous
        printf '%s\n' "$previous"
        ;;
    prepare)
        [[ $image =~ ^ghcr\.io/catchhole-soma/catchhole-backend-java:sha-[a-f0-9]{7,40}$ ]]
        docker pull "$image" >&2
        digest_for "$image"
        ;;
    switch)
        [[ $image =~ ^ghcr\.io/catchhole-soma/catchhole-backend-java@sha256:[a-f0-9]{64}$ ]]
        test "$(digest_for "$image")" = "$image"
        test "$(grep -c '^BACKEND_IMAGE=' api.env)" = 1
        BACKEND_IMAGE="$image" "${compose[@]}" up -d --no-deps backend >&2
        ready=false
        deadline=$((SECONDS + 180))
        while (( SECONDS < deadline )); do
            if probe "$image" >/dev/null 2>&1; then ready=true; break; fi
            sleep 3
        done
        [[ $ready == true ]] || { echo 'Node work probe failed during readiness window' >&2; exit 1; }
        container=$("${compose[@]}" ps --quiet backend)
        test "$(digest_for "$(docker inspect --format '{{.Image}}' "$container")")" = "$image"
        next=$(mktemp ./api.env.rolling.XXXXXX)
        trap 'rm -f -- "$next"' EXIT
        sed "s|^BACKEND_IMAGE=.*$|BACKEND_IMAGE=$image|" api.env > "$next"
        chown --reference=api.env "$next"
        chmod --reference=api.env "$next"
        mv -f -- "$next" api.env
        printf '%s\n' "$image"
        ;;
    *) echo 'Unknown rolling operation' >&2; exit 2 ;;
esac
