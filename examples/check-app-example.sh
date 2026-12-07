#!/usr/bin/env bash
set -euo pipefail
jar=${1:?Pass the built or downloaded engine jar}
src="$(cd "$(dirname "$0")" && pwd)/RivalAppExample.java"
out="$(mktemp -d)"
trap 'rm -rf -- "$out"' EXIT
"${JAVA_HOME:+$JAVA_HOME/bin/}javac" --release 8 -classpath "$jar" -d "$out" "$src"
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -classpath "$out:$jar" RivalAppExample
