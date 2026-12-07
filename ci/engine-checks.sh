#!/usr/bin/env bash
# Black-box checks on a built engine jar. Used by the pull-request pipeline
# and by the release pipeline, so a release is tested exactly like a merge.
# usage: ci/engine-checks.sh <path-to-jar>
set -euo pipefail
jar=$(cd "$(dirname "${1:?Pass the built engine jar}")" && pwd)/$(basename "$1")
root=$(cd "$(dirname "$0")/.." && pwd)
java_bin="${JAVA_HOME:+$JAVA_HOME/bin/}java"
fail=0

echo "== Bench signatures"
while read -r mode expected; do
  case "$mode" in ''|'#'*) continue ;; esac
  if [ "$mode" = default ]; then args=(bench); else args=("--$mode" bench); fi
  actual=$("$java_bin" -jar "$jar" "${args[@]}" | awk '/^bench depth/ {for (i = 1; i <= NF; i++) if ($i == "nodes") print $(i + 1)}')
  if [ "$actual" = "$expected" ]; then echo "ok   $mode $actual"; else echo "FAIL $mode expected $expected got ${actual:-nothing}"; fail=1; fi
done < "$root/ci/bench-signatures.txt"

echo "== Perft against published counts"
while IFS='|' read -r variant depth expected fen; do
  case "$variant" in ''|'#'*) continue ;; esac
  # The FEN is passed as separate words, as the engine's command line expects.
  # shellcheck disable=SC2086
  actual=$("$java_bin" -jar "$jar" "$variant" "$depth" $fen | awk '/^perft depth/ {print $NF}')
  if [ "$actual" = "$expected" ]; then echo "ok   $variant $depth $actual  $fen"; else echo "FAIL $variant $depth expected $expected got ${actual:-nothing}  $fen"; fail=1; fi
done < "$root/ci/perft.txt"

echo "== UCI protocol suite (default evaluation)"
"${PYTHON:-python3}" "$root/src/test/protocol/test_uci.py" "$jar" "$java_bin" > protocol-default.log 2>&1 \
  && tail -1 protocol-default.log || { tail -40 protocol-default.log; echo "FAIL protocol default"; fail=1; }

echo "== UCI protocol suite (--original evaluation)"
"${PYTHON:-python3}" "$root/src/test/protocol/test_uci.py" "$jar" "$java_bin" --original > protocol-original.log 2>&1 \
  && tail -1 protocol-original.log || { tail -40 protocol-original.log; echo "FAIL protocol original"; fail=1; }

echo "== App example against the jar alone"
"$root/examples/check-app-example.sh" "$jar" || { echo "FAIL app example"; fail=1; }

exit "$fail"
