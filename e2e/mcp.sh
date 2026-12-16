#!/usr/bin/env bash
# End to end: the real IDE with the built plugin, and an external MCP client calling every Shardview tool.
#   e2e/mcp.sh IDE_DIR PLUGIN_ZIP ENGINE_URL SCREENSHOT_DIR
# The engine must hold testdata/ (e2e/engine.sh start or load).
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
ide="$1" zip="$2" engine="$3" shots="$4"
sse="http://127.0.0.1:${SHARDVIEW_MCP_PORT:-64950}/sse"

trap '"$here/ide.sh" stop' EXIT
"$here/ide.sh" start "$ide" "$zip" "$engine"

failures=0
# expect TOOL ARGS_JSON EXIT_CODE TEXT: the call exits with EXIT_CODE and its output contains TEXT.
expect() {
    local tool="$1" args="$2" code="$3" text="$4" out rc=0
    out="$(uv run --quiet --script "$here/mcp_call.py" "$sse" "$tool" "$args" 2>&1)" || rc=$?
    if [[ $rc -eq $code && $out == *"$text"* ]]; then
        echo "  ok    $tool $args"
    else
        echo "  FAIL  $tool $args: exit $rc, wanted $code with '$text'; got: ${out:0:300}"
        failures=$((failures + 1))
    fi
}

expect list_connections '{}' 0 '"name":"local"'
expect cluster_health '{"connection":"local"}' 0 '"status":"green"'
expect list_indices '{"connection":"local"}' 0 '"index":"books"'
expect get_mapping '{"connection":"local","index":"authors"}' 0 '"name"'
expect search '{"connection":"local","index":"books","query":"{\"query\":{\"match\":{\"title\":\"dune\"}}}"}' 0 '"_id":"1"'
expect count '{"connection":"local","index":"books"}' 0 '{"count":25}'
expect get_document '{"connection":"local","index":"books","id":"25"}' 0 'Frankenstein'
expect get_document '{"connection":"local","index":"books","id":"999"}' 1 "Document '999' not found in index 'books'."
expect count '{"connection":"nope","index":"books"}' 1 "No connection named 'nope'"

mkdir -p "$shots"
"$here/ide.sh" screenshot "$shots/ide.png"
echo "  screenshot $shots/ide.png"

exit $((failures > 0))
