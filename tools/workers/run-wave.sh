#!/usr/bin/env bash
# Launch the four HyperDM implementation workers in parallel.
#
# Each worker gets its own spec file from tools/workers/ and writes to its own log.
# The lead (the coordinating agent) owns every Gradle build, emulator run and test
# execution, so git-write and Gradle commands are denied at the harness level rather
# than only in the prompt.
set -uo pipefail

REPO="${REPO:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
LOG_DIR="$REPO/tools/workers/logs"
CLAUDE="${CLAUDE:-claude}"

mkdir -p "$LOG_DIR"
cd "$REPO" || exit 1

DENY=(
  "Bash(git commit:*)" "Bash(git push:*)" "Bash(git add:*)" "Bash(git reset:*)"
  "Bash(git checkout:*)" "Bash(git stash:*)" "Bash(git restore:*)" "Bash(git clean:*)"
  "Bash(gradlew:*)" "Bash(./gradlew:*)" "Bash(./gradlew.bat:*)" "Bash(gradle:*)"
  "Bash(adb:*)"
)

PREAMBLE="You are a parallel implementation worker on the HyperDM Android repo.
Your full task specification is the file at the path given below. Read it first and follow it
exactly. Work only inside the files it says you own. Do not run Gradle. Do not commit.
When you are done, print the short report the spec asks for.

SPEC FILE: "

run_worker() {
  local name="$1"
  local spec="$REPO/tools/workers/$1.md"
  local log="$LOG_DIR/$name.log"
  {
    echo "=== started $(date -Iseconds) ==="
    "$CLAUDE" -p "${PREAMBLE}${spec}" \
      --output-format json \
      --permission-mode acceptEdits \
      --allowedTools "Read" "Edit" "Write" "Grep" "Glob" "Bash" \
      --disallowedTools "${DENY[@]}" \
      --max-turns 120
    echo "=== exit $? at $(date -Iseconds) ==="
  } >"$log" 2>&1
}

run_worker A-browser-context-model &
pid_a=$!
run_worker B-app-context-sheet &
pid_b=$!
run_worker C-theme-brand &
pid_c=$!
run_worker D-downloads-settings-layout &
pid_d=$!

echo "A=$pid_a B=$pid_b C=$pid_c D=$pid_d"
wait "$pid_a" "$pid_b" "$pid_c" "$pid_d"
echo "=== all workers finished $(date -Iseconds) ==="
