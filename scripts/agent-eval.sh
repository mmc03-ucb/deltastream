#!/usr/bin/env bash
# Scores the break-investigation agent against the labelled breaks.
#   scripts/agent-eval.sh            offline playbook only (no API key, no cost)
#   scripts/agent-eval.sh --claude   also Claude with each prompt variant (needs ANTHROPIC_API_KEY; ~16 agent runs, billed)
set -euo pipefail
cd "$(dirname "$0")/.."

JAR=server/target/deltastream-server-0.1.0-SNAPSHOT.jar
[[ -f "$JAR" ]] || ./mvnw -q -B -DskipTests package
PORT=${PORT:-18080}
OUT=bench-results
mkdir -p "$OUT"

java -jar "$JAR" --server.port="$PORT" --deltastream.agent.mode=mock >/tmp/deltastream-eval.log 2>&1 &
PID=$!
trap 'kill $PID 2>/dev/null || true' EXIT
for _ in $(seq 1 60); do curl -sf "localhost:$PORT/api/agent/status" >/dev/null && break; sleep 1; done

run() { # planner variant
  local file="$OUT/agent-eval-$1-$2.json"
  curl -sf -X POST "localhost:$PORT/api/agent/eval?planner=$1&variant=$2" -o "$file"
  python3 -c "import json,sys; r=json.load(open('$file')); print(f\"{r['planner']:>14} {sys.argv[1]:<16} {r['correct']}/{r['cases']} correct  {r['meanToolCalls']:.1f} tool calls/break  {r['inputTokens']} in / {r['outputTokens']} out tokens\")" "$2"
}

run mock investigator-v2
if [[ "${1:-}" == "--claude" ]]; then
  : "${ANTHROPIC_API_KEY:?set ANTHROPIC_API_KEY to evaluate Claude}"
  run claude investigator-v1
  run claude investigator-v2
fi
