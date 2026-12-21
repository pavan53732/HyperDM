#!/usr/bin/env bash
# Capture one screen from the connected device: PNG + UI Automator XML.
#
# Usage: capture.sh <out-prefix> [settle-seconds]
#   ADB_SERIAL   device serial (default: first attached device from adb devices)
#   CAPTURE_DIR  output directory (default: <repo>/captures/1dm-phone)
#
# Git Bash mangles absolute POSIX paths handed to Windows binaries, so the remote
# device path needs MSYS_NO_PATHCONV=1 while the local destination needs cygpath.
set -uo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe}"
SERIAL="${ADB_SERIAL:-$("$ADB" devices | awk '$2 == "device" { print $1; exit }')}"
OUT_DIR="${CAPTURE_DIR:-$REPO_ROOT/captures/1dm-phone}"
PREFIX="${1:?usage: capture.sh <prefix> [settle]}"
SETTLE="${2:-2}"
REMOTE="/sdcard/ui_dump.xml"

mkdir -p "$OUT_DIR"
sleep "$SETTLE"

# Remote path: keep POSIX form. Local path: give adb.exe a Windows path.
export MSYS_NO_PATHCONV=1
"$ADB" -s "$SERIAL" exec-out screencap -p > "$OUT_DIR/$PREFIX.png" 2>/dev/null
"$ADB" -s "$SERIAL" shell uiautomator dump "$REMOTE" >/dev/null 2>&1
"$ADB" -s "$SERIAL" pull "$REMOTE" "$(cygpath -w "$OUT_DIR/$PREFIX.xml")" >/dev/null 2>&1
"$ADB" -s "$SERIAL" shell rm -f "$REMOTE" >/dev/null 2>&1

[ -f "$OUT_DIR/$PREFIX.png" ] && echo "ok  $PREFIX.png" || echo "MISSING $PREFIX.png"
[ -f "$OUT_DIR/$PREFIX.xml" ] && echo "ok  $PREFIX.xml" || echo "MISSING $PREFIX.xml"
