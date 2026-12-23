#!/usr/bin/env bash
# Builds and runs rbmk-sim: the offline RBMK kernel, no game required.
#
#   ./run.sh steady | rodworth | pomber | scram | scramvoid | runaway
#
# Default scenario: steady. Compiles with JDK 8 (same toolchain as the mod),
# output in out/.
set -euo pipefail
cd "$(dirname "$0")"

SCENARIO="${1:-steady}"
# Ignore a broken ambient JAVA_HOME (this box has one pointing at nothing,
# and it may simply be unset under `set -u`); use the pinned toolchain
# unless the caller really means otherwise.
FIXED_JDK8="D:/DSH/toolchain/jdk8/jdk8u512-b09"
if [ ! -x "${JAVA_HOME:-}/bin/javac" ] && [ -x "$FIXED_JDK8/bin/javac" ]; then
  JAVA_HOME="$FIXED_JDK8"
fi
# Portable fallback (e.g. Faggy's Debian box): any javac on PATH is fine.
# The kernel targets JDK 8 but compiles cleanly on newer JDKs too.
if [ ! -x "$JAVA_HOME/bin/javac" ] && command -v javac >/dev/null 2>&1; then
  JAVAC="javac"
  JAVA="java"
else
  JAVAC="$JAVA_HOME/bin/javac"
  JAVA="$JAVA_HOME/bin/java"
fi

find src stubs -name '*.java' > sources.txt
mkdir -p out
"$JAVAC" -nowarn -encoding UTF-8 -d out @sources.txt
"$JAVA" -cp out com.hbmzz.rbmk.sim.Main "$SCENARIO"