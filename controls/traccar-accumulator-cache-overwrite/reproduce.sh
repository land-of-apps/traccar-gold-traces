#!/usr/bin/env bash
# Rebuilds the appmap-base and appmap-head branches for this case in ./repo and runs the gold
# trace comparison. With RECORD=1 it also re-records and blesses on both branches.
set -euo pipefail
cd "$(dirname "$0")"

UPSTREAM="https://github.com/traccar/traccar"
BASE="b0cef79bc701734600ce853b944caf6824e5658c"   # the commit before the change
HEAD="2710d25d83687d4e828cc6dfd7fad5c0f5d5209d"   # the change (squash commit of PR 5948)
GOLD_DIR="gold_traces"

SKILLS="${SKILLS:-$PWD/../../skills}"
if [ ! -d "$SKILLS/appmap-review" ]; then
  git clone --depth 1 https://github.com/getappmap/skills "$SKILLS"
fi
APPMAP="${APPMAP:-$HOME/.appmap/bin/appmap}"
if ! command -v "$APPMAP" >/dev/null 2>&1 && ! command -v appmap >/dev/null 2>&1; then
  echo "AppMap CLI not found. Install the AppMap IDE extension (it installs ~/.appmap/bin/appmap)" >&2
  echo "or put 'appmap' on PATH, then run again." >&2
  exit 1
fi

if [ ! -d repo/.git ]; then
  # Blobless clone: the repository is large and only two commits are needed.
  git clone --filter=blob:none "$UPSTREAM" repo
fi
cd repo

apply() {  # branch  upstream-sha  files-subdir
  git checkout -q -B "$1" "$2"
  cp -R "../files/$3/." .
  git add -A
  git -c user.name=goldtrace -c user.email=goldtrace@example.invalid commit -q -m "appmap: recording config, tests and gold traces on $3"
}
apply appmap-base "$BASE" base
apply appmap-head "$HEAD" head

if [ "${RECORD:-0}" = "1" ]; then
  # The record command in the manifest is ./gradlew test -Pappmap -PappmapIgnoreTestFailures=true
  # --tests <Class.method>..., run from the repository root. The build has no toolchain block, so
  # the test JVM is the one Gradle runs on: JAVA_HOME must point at a JDK 21 or newer (the
  # October 2025 revision compiles for Java 17, the July 2026 one for Java 21; both were recorded
  # on Temurin 25). One of the stage 5 tests fails by design on the base branch (see README), so
  # the manifest makes the test task ignore failures and the recordings are still produced.
  if [ -z "${JAVA_HOME:-}" ] && command -v /usr/libexec/java_home >/dev/null 2>&1; then
    JAVA_HOME="$(/usr/libexec/java_home -v 21+ 2>/dev/null || true)"; export JAVA_HOME
  fi
  if [ -z "${JAVA_HOME:-}" ]; then
    echo "Set JAVA_HOME to a JDK 21 or newer to re-record." >&2; exit 1
  fi
  for b in appmap-base appmap-head; do
    git checkout -q "$b"
    node "$SKILLS/appmap-gold-traces/assets/manage.mjs" check  --dir "$GOLD_DIR" --record
    node "$SKILLS/appmap-gold-traces/assets/manage.mjs" update --dir "$GOLD_DIR"
    git add -A
    git -c user.name=goldtrace -c user.email=goldtrace@example.invalid commit -q -m "appmap: re-recorded gold traces on $b" || true
  done
fi

git checkout -q appmap-head
node "$SKILLS/appmap-review/assets/review.mjs" compare --base appmap-base --head appmap-head --dir "$GOLD_DIR" --workspace "/tmp/appmap-review-traccar-accumulators"
echo
echo "Interpret the compare output with skills/appmap-review/SKILL.md. The review that was written from it is ../REVIEW.md."
