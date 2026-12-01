#!/usr/bin/env bash
# Builds the engine and runs every benchmark, writing machine-readable results to bench-results/.
#   scripts/bench.sh            full run (~3 min on a 10-core laptop)
#   scripts/bench.sh --quick    CI smoke run (~5 s)
set -euo pipefail
cd "$(dirname "$0")/.."

QUICK=""
[[ "${1:-}" == "--quick" ]] && QUICK="--quick"
OUT=bench-results
JAR=bench/target/deltastream-bench.jar
mkdir -p "$OUT"

if [[ ! -f "$JAR" || -n "$(find engine/src bench/src -newer "$JAR" -name '*.java' 2>/dev/null | head -1)" ]]; then
  ./mvnw -q -B -DskipTests -pl bench -am package
fi

JVM_OPTS=(-Xms4g -Xmx4g -XX:+AlwaysPreTouch -XX:+UseG1GC)
[[ -n "$QUICK" ]] && JVM_OPTS=(-Xmx1g)

echo "### load harness"
java "${JVM_OPTS[@]}" -jar "$JAR" $QUICK --out "$OUT"

if [[ -z "$QUICK" ]]; then
  echo "### GC-free check: whole steady-state run under Epsilon (a no-op GC that never collects)"
  java -XX:+UnlockExperimentalVMOptions -XX:+UseEpsilonGC -Xms768m -Xmx768m -XX:+AlwaysPreTouch \
       -jar "$JAR" --scenario alloc --out "$OUT/epsilon" | tee "$OUT/epsilon.txt"

  echo "### JMH microbenchmarks (with allocation profiler)"
  java -cp "$JAR" org.openjdk.jmh.Main -prof gc -rf json -rff "$OUT/jmh.json" \
       'io.deltastream.bench.jmh.*' | tee "$OUT/jmh.txt" | grep -E '^(Benchmark|[A-Z][a-zA-Z]+Benchmark\.)' || true
fi
echo "results in $OUT/"
