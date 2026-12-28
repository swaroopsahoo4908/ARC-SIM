#!/bin/bash
# Works out how to start Arc-Sim on this Mac: finds ArcSim.jar next to ArcSim.app, checks for Java, and picks the memory.
# Contents/MacOS/ArcSim, the app's compiled launcher (tools/launcher/arcsim.c), runs this with --plan, reads the lines
# it prints (Java's home, then Java's arguments) and runs Java inside itself. macOS 26 shows no menu bar icon for an
# app whose main program is a script that hands over to Java. If the launcher can't load that Java, it runs this
# without --plan, which starts Java the old way: everything works then but the menu bar icon.

MIN_JAVA_MAJOR=17

# Contents/Resources/start.sh -> walk up to the folder containing ArcSim.app, where ArcSim.jar should live.
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)"
BUNDLE_PARENT="$(dirname "$APP_DIR")"
JAR="$BUNDLE_PARENT/ArcSim.jar"

if [ ! -f "$JAR" ]; then
    osascript -e "display alert \"Arc-Sim\" message \"ArcSim.jar was not found next to ArcSim.app. Keep ArcSim.app in the same folder as ArcSim.jar.\" as critical" >/dev/null 2>&1
    exit 1
fi

if ! command -v java >/dev/null 2>&1; then
    osascript -e 'display alert "Arc-Sim" message "No Java runtime was found on this Mac. Install a free Java 17 or newer runtime (e.g. from https://adoptium.net) and try again." as critical' >/dev/null 2>&1
    exit 1
fi

JAVA_MAJOR=$(java -version 2>&1 | head -1 | sed -E 's/.*"([0-9]+)\..*/\1/')
if [ -z "$JAVA_MAJOR" ]; then
    JAVA_MAJOR=$(java -version 2>&1 | head -1 | sed -E 's/.*"([0-9]+)".*/\1/')
fi
if [ -n "$JAVA_MAJOR" ] && [ "$JAVA_MAJOR" -lt "$MIN_JAVA_MAJOR" ] 2>/dev/null; then
    osascript -e "display alert \"Arc-Sim\" message \"Java $JAVA_MAJOR was found, but Arc-Sim needs Java $MIN_JAVA_MAJOR or newer. Install an updated runtime from https://adoptium.net and try again.\" as critical" >/dev/null 2>&1
    exit 1
fi

# Memory: the web version's budget (Hosting tab, default 4 GB) plus 3 GB for the app itself, capped at 3/4 of RAM.
CONFIG="$BUNDLE_PARENT/.arc-sim-config.properties"
cfg() { [ -f "$CONFIG" ] && grep -E "^field\.$1=" "$CONFIG" | tail -1 | cut -d= -f2- | tr -d '[:space:]\\'; }
WEB_GB=$(cfg hosting.webMemoryGb)
case "$WEB_GB" in ''|*[!0-9.]*) WEB_GB=4 ;; esac
HEAP_GB=$(awk -v w="$WEB_GB" 'BEGIN { h = int(w + 3 + 0.999); if (h < 4) h = 4; print h }')
RAM_GB=$(( $(sysctl -n hw.memsize 2>/dev/null || echo 17179869184) / 1073741824 ))
CAP_GB=$(( RAM_GB * 3 / 4 ))
[ "$CAP_GB" -ge 2 ] && [ "$HEAP_GB" -gt "$CAP_GB" ] && HEAP_GB=$CAP_GB
JAVA_OPTS=("-Xmx${HEAP_GB}g")
# "Hide the Dock icon" on the Hosting tab: Arc-Sim lives in the menu bar only.
[ "$(cfg hosting.menuBarOnly)" = "true" ] && JAVA_OPTS+=("-Dapple.awt.UIElement=true")

if [ "$1" = "--plan" ]; then
    java -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java\.home = //p' | head -1
    printf '%s\n' "${JAVA_OPTS[@]}" -jar "$JAR"
    exit 0
fi

exec java "${JAVA_OPTS[@]}" -jar "$JAR" "$@" >/tmp/arcsim_app_log.txt 2>&1
