#!/usr/bin/env bash
# Runs the debug 1000-tab stress harness on the API 37 emulator and verifies
# distinct page-ready markers from logcat.
#
# Usage: tools/stress/run_tab_stress.sh <count> <mode> [extra am args...]
#   mode: fast | slow | timeout | heavy | mixed
# Example:
#   tools/stress/run_tab_stress.sh 1000 fast --ez stress_switch true --ei stress_close_during_load 5 --ez stress_pressure true --ez stress_retry true
#
# Requires: booted emulator, installed debug APK, adb on PATH or under the Android SDK.
set -u

COUNT="${1:?count required}"
MODE="${2:?mode required}"
shift 2

ADB="${ADB:-${LOCALAPPDATA:-$HOME/AppData/Local}/Android/Sdk/platform-tools/adb.exe}"
SERIAL="${SERIAL:-emulator-5554}"
TAG="HYPERDM_STRESS"
OUT="$(mktemp -t hyperdm-stress-XXXXXX.log)"
DEADLINE=$(( $(date +%s) + COUNT * 2 + 180 ))

echo "log: $OUT"
"$ADB" -s "$SERIAL" logcat -c
"$ADB" -s "$SERIAL" shell am force-stop com.hyperdm.app
"$ADB" -s "$SERIAL" shell am start -W -n com.hyperdm.app/.MainActivity \
    --ei stress_count "$COUNT" --es stress_mode "$MODE" "$@" >/dev/null

while [ "$(date +%s)" -lt "$DEADLINE" ]; do
    "$ADB" -s "$SERIAL" logcat -d -s "$TAG" > "$OUT" 2>/dev/null
    if grep -q "summary" "$OUT"; then
        SUMMARY=$(grep "summary" "$OUT" | tail -1)
        MARKERS=$(sed -n 's/.*marker=\([0-9][0-9]*\).*/\1/p' "$OUT" | sort -n -u | wc -l)
        FAILED=$(sed -n 's/.*failed id=\([^ ]*\).*/\1/p' "$OUT" | sort -u | wc -l)
        UNMARKED=$(printf '%s\n' "$SUMMARY" | sed -n 's/.*unmarked=\([0-9][0-9]*\).*/\1/p')
        OVER_CAP=$(printf '%s\n' "$SUMMARY" | sed -n 's/.*maxLiveOverCap=\([0-9][0-9]*\).*/\1/p')
        echo "$SUMMARY"
        echo "external_check distinctMarkers=$MARKERS failedIds=$FAILED unmarked=${UNMARKED:-n/a} maxLiveOverCap=${OVER_CAP:-n/a}"
        exit 0
    fi
    sleep 5
done

echo "TIMEOUT: no summary within the deadline" >&2
tail -20 "$OUT" >&2
exit 1
