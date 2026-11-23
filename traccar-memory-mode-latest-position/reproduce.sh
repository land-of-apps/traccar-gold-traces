#!/usr/bin/env bash
# Rebuilds the appmap-base and appmap-head branches for this case in ./repo and runs the gold
# trace comparison. With RECORD=1 it also re-runs the tests and re-records.
set -euo pipefail
cd "$(dirname "$0")"

UPSTREAM="https://github.com/traccar/traccar"
BASE="9aea33b8418c0651f23527e596142e36ba5a9025"
HEAD="f8f043d98358a1e4949df53de8dca7b7aecf1080"
GOLD_DIR="gold_traces"

SKILLS="${SKILLS:-$PWD/../skills}"
if [ ! -d "$SKILLS/appmap-review" ]; then
  git clone --depth 1 https://github.com/getappmap/skills "$SKILLS"
fi

if [ ! -d repo/.git ]; then
  # Blobless clone, and an ordinary clone rather than a worktree: the agent collects no git
  # metadata inside a linked worktree.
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
  # The build compiles for Java 21 and has no toolchain block, so JAVA_HOME must be a JDK 21 or
  # newer. Three of the four memory-mode tests fail on appmap-head by design, which is why the
  # manifest's runner passes -PappmapIgnoreTestFailures=true.
  for b in appmap-base appmap-head; do
    git checkout -q "$b"
    node "$SKILLS/appmap-gold-traces/assets/manage.mjs" check  --dir "$GOLD_DIR" --record
    node "$SKILLS/appmap-gold-traces/assets/manage.mjs" update --dir "$GOLD_DIR" --record
    git add -A
    git -c user.name=goldtrace -c user.email=goldtrace@example.invalid commit -q -m "appmap: re-recorded gold traces on $b" || true
  done
fi

git checkout -q appmap-head
node "$SKILLS/appmap-review/assets/review.mjs" compare \
  --base appmap-base --head appmap-head --dir "$GOLD_DIR" --workspace /tmp/appmap-review-traccar-5936
echo
echo "Interpret the compare output with skills/appmap-review/SKILL.md. The review written from it is ../REVIEW.md."
