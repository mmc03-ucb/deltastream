#!/usr/bin/env bash
# Starts the packaged server and captures README screenshots with headless Chrome.
set -euo pipefail
cd "$(dirname "$0")/.."
CHROME=${CHROME:-"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"}
JAR=server/target/deltastream-server-0.1.0-SNAPSHOT.jar
PORT=${PORT:-18081}
mkdir -p docs/screenshots

java -jar "$JAR" --server.port="$PORT" --deltastream.agent.mode=mock >/tmp/deltastream-shots.log 2>&1 &
PID=$!
trap 'kill $PID 2>/dev/null || true' EXIT
for _ in $(seq 1 60); do curl -sf "localhost:$PORT/api/summary" >/dev/null && break; sleep 1; done

shot() { # name hash height
  "$CHROME" --headless=new --disable-gpu --hide-scrollbars --force-device-scale-factor=2 \
    --window-size=1440,"$3" --virtual-time-budget=6000 \
    --screenshot="docs/screenshots/$1.png" "http://localhost:$PORT/#$2" >/dev/null 2>&1
  echo "docs/screenshots/$1.png"
}
shot positions blotter 1000
shot lifecycle "contract/${CONTRACT:-2}" 1500
shot performance performance 1900
shot breaks breaks/BRK-002 1500
shot assistant assistant/demo 800
