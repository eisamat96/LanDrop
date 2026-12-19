#!/bin/bash
# Debug: ask a running app (started with LANDROP_SHOT_DIR) for a screenshot. Usage: ./shot.sh <name> | nav:<pair|devices|show|hide>
#        | click:<x>,<y> | move:<x>,<y> | scroll:<x>,<y>,<notches> | key:<VK name, e.g. SPACE or shift+SLASH> | type:<text> | close
dir="${LANDROP_SHOT_DIR:-/tmp/landrop-shots}"
rm -f "$dir/$1.png"; echo "$1" > "$dir/trigger"
case "$1" in nav:*|click:*|move:*|scroll:*|key:*|type:*|close) sleep 0.8; exit 0;; esac
for _ in $(seq 1 30); do [ -f "$dir/$1.png" ] && { echo "$dir/$1.png"; exit 0; }; sleep 0.3; done
echo "no screenshot (is the app running with LANDROP_SHOT_DIR=$dir?)" >&2; exit 1
