#!/usr/bin/env bash
# One search engine at a time in Docker, security off, 512 MB heap, loaded with testdata/.
#   e2e/engine.sh list                 (the supported engines, one per line)
#   e2e/engine.sh image ENGINE         (its Docker image)
#   e2e/engine.sh start ENGINE         (prints the URL once the data is in)
#   e2e/engine.sh load URL             (loads testdata/ into an engine started elsewhere, such as a CI service)
#   e2e/engine.sh stop                 (removes the container, and the image if start had to pull it)
#   e2e/engine.sh version [URL]
# The CI workflow runs the same images as services; keep both lists in step.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
name=shardview-engine
port="${SHARDVIEW_ENGINE_PORT:-19200}"
url="http://127.0.0.1:$port"
pulled="$root/build/engine-pulled-image"

engines=(elasticsearch-8 elasticsearch-9 opensearch-2 opensearch-3)

image_of() {
    case "$1" in
        elasticsearch-8) echo "docker.elastic.co/elasticsearch/elasticsearch:8.19.26" ;;
        elasticsearch-9) echo "docker.elastic.co/elasticsearch/elasticsearch:9.6.0" ;;
        opensearch-2) echo "opensearchproject/opensearch:2.19.9" ;;
        opensearch-3) echo "opensearchproject/opensearch:3.10.1" ;;
        *) echo "unknown engine: $1 (one of: ${engines[*]})" >&2; return 64 ;;
    esac
}

start() {
    local engine="$1" image
    image="$(image_of "$engine")"
    stop >/dev/null
    if ! docker image inspect "$image" >/dev/null 2>&1; then
        echo "$image" > "$pulled"
    fi
    # The disk threshold would leave every shard unassigned on a nearly full host; the data here is a few kilobytes.
    local env=(-e discovery.type=single-node -e cluster.routing.allocation.disk.threshold_enabled=false -e "ES_JAVA_OPTS=-Xms512m -Xmx512m" -e "OPENSEARCH_JAVA_OPTS=-Xms512m -Xmx512m")
    if [[ $engine == elasticsearch-* ]]; then
        env+=(-e xpack.security.enabled=false -e xpack.ml.enabled=false)
    else
        env+=(-e DISABLE_SECURITY_PLUGIN=true -e DISABLE_INSTALL_DEMO_CONFIG=true)
    fi
    docker run -d --name "$name" --label shardview=engine --memory 1200m -p "127.0.0.1:$port:9200" "${env[@]}" "$image" >/dev/null

    for _ in $(seq 120); do
        if curl -sf "$url/_cluster/health?wait_for_status=yellow&timeout=1s" >/dev/null 2>&1; then break; fi
        sleep 2
    done
    curl -sf "$url/_cluster/health" >/dev/null || { docker logs --tail 50 "$name" >&2; return 1; }
    load "$url"
    echo "$url"
}

load() {
    local target="$1"
    for _ in $(seq 120); do
        if curl -sf "$target/_cluster/health?wait_for_status=yellow&timeout=1s" >/dev/null 2>&1; then break; fi
        sleep 2
    done
    for index in books authors; do
        curl -sf -X DELETE "$target/$index" >/dev/null 2>&1 || true
        curl -sf -X PUT "$target/$index" -H 'Content-Type: application/json' --data-binary "@$root/testdata/$index.mapping.json" >/dev/null
    done
    curl -sf -X POST "$target/_bulk?refresh=true" -H 'Content-Type: application/x-ndjson' \
        --data-binary "@$root/testdata/books.ndjson" | grep -q '"errors":false'
    # OpenSearch creates its own system indices a few seconds after startup, and the cluster is yellow while one initializes:
    # wait for green five times in a row.
    local greens=0
    for _ in $(seq 60); do
        if curl -sf "$target/_cluster/health?wait_for_status=green&timeout=1s" >/dev/null 2>&1; then greens=$((greens + 1)); else greens=0; fi
        [[ $greens -ge 5 ]] && return 0
        sleep 1
    done
    return 1
}

stop() {
    docker rm -f "$name" >/dev/null 2>&1 || true
    if [[ -f "$pulled" ]]; then
        docker rmi "$(cat "$pulled")" >/dev/null 2>&1 || true
        rm -f "$pulled"
    fi
}

case "${1:-}" in
    list) printf '%s\n' "${engines[@]}" ;;
    image) image_of "$2" ;;
    start) mkdir -p "$root/build"; start "$2" ;;
    load) load "$2" ;;
    stop) stop ;;
    version) curl -sf "${2:-$url}" | python3 -c 'import json,sys; d=json.load(sys.stdin)["version"]; print(d.get("distribution","elasticsearch"), d["number"])' ;;
    *) echo "usage: $0 list | image ENGINE | start ENGINE | load URL | stop | version [URL]" >&2; exit 64 ;;
esac
