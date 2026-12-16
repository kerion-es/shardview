#!/usr/bin/env bash
# Runs the real IDE on a virtual display with the built plugin installed and its MCP server on.
#   e2e/ide.sh start IDE_DIR PLUGIN_ZIP ENGINE_URL   (waits until the MCP server answers)
#   e2e/ide.sh screenshot FILE.png
#   e2e/ide.sh tour DIR ENGINE_URL      (drives the Shardview tool window and settings, and saves default.png, mapping.png, search.png, settings.png and connection.png there)
#   e2e/ide.sh stop
# The sandbox lives in build/e2e; the IDE's log is build/e2e/log/idea.log.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
sandbox="$root/build/e2e"
pidfile="$sandbox/ide.pid"
port="${SHARDVIEW_MCP_PORT:-64950}"

stop() {
    if [[ -f "$pidfile" ]]; then
        local pid
        pid="$(cat "$pidfile")"
        # The IDE was started as its own session leader: its process group holds Xvfb and the IDE JVM.
        kill -TERM -- "-$pid" 2>/dev/null || true
        for _ in $(seq 30); do kill -0 -- "-$pid" 2>/dev/null || break; sleep 1; done
        kill -KILL -- "-$pid" 2>/dev/null || true
        rm -f "$pidfile"
    fi
}

start() {
    local ide="$1" zip="$2" engine="$3"
    stop
    rm -rf "$sandbox"
    mkdir -p "$sandbox"/{config/options,system,plugins,log,project}
    unzip -q "$zip" -d "$sandbox/plugins"
    cat > "$sandbox/config/options/mcpServer.xml" <<EOF
<application>
  <component name="McpServerSettings">
    <option name="enableMcpServer" value="true" />
    <option name="mcpServerPort" value="$port" />
  </component>
</application>
EOF
    cat > "$sandbox/config/options/shardview.xml" <<EOF
<application>
  <component name="Shardview">
    <option name="connections">
      <ConnectionBean>
        <option name="name" value="local" />
        <option name="url" value="$engine" />
      </ConnectionBean>
    </option>
  </component>
</application>
EOF
    cat > "$sandbox/idea.properties" <<EOF
idea.config.path=$sandbox/config
idea.system.path=$sandbox/system
idea.plugins.path=$sandbox/plugins
idea.log.path=$sandbox/log
EOF
    cp "$ide/bin/idea64.vmoptions" "$sandbox/idea.vmoptions"
    cat >> "$sandbox/idea.vmoptions" <<EOF
-Xmx2g
-Djb.consents.confirmation.enabled=false
-Djb.privacy.policy.text=<!--999.999-->
-Didea.trust.all.projects=true
-Didea.initially.ask.config=never
-Dide.show.tips.on.startup.default.value=false
-Dide.native.launcher=true
-Didea.is.internal=false
EOF

    # shellcheck disable=SC2016 # The inner shell expands DISPLAY, which xvfb-run has just set.
    IDEA_PROPERTIES="$sandbox/idea.properties" IDEA_VM_OPTIONS="$sandbox/idea.vmoptions" \
        setsid xvfb-run -a -s "-screen 0 1400x960x24 -ac" \
        sh -c 'echo "$DISPLAY" > "$0"; exec "$1" "$2"' "$sandbox/display" "$ide/bin/idea.sh" "$sandbox/project" \
        > "$sandbox/log/stdout.log" 2>&1 < /dev/null &
    echo $! > "$pidfile"

    for _ in $(seq 180); do
        local rc=0
        curl -s -o /dev/null --max-time 1 "http://127.0.0.1:$port/sse" || rc=$?
        # curl times out on the open event stream (exit 28) once the server is up.
        if [[ $rc -eq 0 || $rc -eq 28 ]]; then return 0; fi
        sleep 1
    done
    echo "MCP server did not answer on port $port; see $sandbox/log/idea.log" >&2
    return 1
}

screenshot() {
    ffmpeg -loglevel error -y -f x11grab -draw_mouse 0 -video_size 1380x920 -i "$(cat "$sandbox/display")+10,20" -frames:v 1 "$1"
}

# The screen is fixed, so the controls are always where these coordinates put them.
tour() {
    local dir="$1" engine="$2"
    export DISPLAY
    DISPLAY="$(cat "$sandbox/display")"
    mkdir -p "$dir"
    click() { xdotool mousemove "$(($1 + 10))" "$(($2 + 20))" click 1; }
    xdotool key ctrl+shift+a
    sleep 2
    xdotool type --delay 80 Shardview
    sleep 3
    xdotool key Return
    sleep 4
    screenshot "$dir/default.png" # the tool window at its default size
    xdotool key ctrl+shift+apostrophe # maximize the tool window
    sleep 2
    xdotool mousemove 710 612 mousedown 1 mousemove 710 400 mousemove 710 300 mouseup 1 # the table keeps most of the height, so give the editors the room for the screenshots
    sleep 1
    click 200 192 # the first index row, to focus the table
    # The list is sorted by name and may hold system indices (OpenSearch records query insights), so count to books.
    local row
    row="$(curl -sf "$engine/_cat/indices?h=index&s=index" | grep -nx books | cut -d: -f1)"
    xdotool key --repeat "$((row - 1))" --delay 100 Down
    sleep 3
    screenshot "$dir/mapping.png"
    click 152 306 # the Console tab
    sleep 1
    click 93 354 # Run
    sleep 5
    screenshot "$dir/search.png"
    click 305 134 # Settings
    sleep 4
    window_shot Settings "$dir/settings.png"
    xdotool mousemove 610 271 click --repeat 2 --delay 120 1 # double-click the connection to edit it (600,251 in the screenshot)
    sleep 2
    xdotool key alt+t # Test Connection
    sleep 4
    window_shot "Edit Connection" "$dir/connection.png"
    xdotool key Escape
    sleep 1
    xdotool key Escape
}

# window_shot TITLE FILE: just that window, for a dialog the virtual display shows without a frame.
window_shot() {
    local geometry
    geometry="$(xwininfo -root -children | grep -F "\"$1\"" | grep -o '[0-9]*x[0-9]*+[0-9]*+[0-9]*' | head -n 1 || true)"
    [[ -n $geometry ]] || { echo "no window named $1" >&2; return 1; }
    ffmpeg -loglevel error -y -f x11grab -draw_mouse 0 -video_size "${geometry%%+*}" \
        -i "$DISPLAY+$(cut -d+ -f2 <<<"$geometry"),$(cut -d+ -f3 <<<"$geometry")" -frames:v 1 "$2"
}

case "${1:-}" in
    tour) tour "$2" "$3" ;;
    start) shift; start "$@" ;;
    screenshot) screenshot "$2" ;;
    stop) stop ;;
    *) echo "usage: $0 start IDE_DIR PLUGIN_ZIP ENGINE_URL | screenshot FILE.png | tour DIR ENGINE_URL | stop" >&2; exit 64 ;;
esac
