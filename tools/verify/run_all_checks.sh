#!/usr/bin/env bash
# HyperDM reproducible verification runner (Windows Git Bash).
# Usage: tools/verify/run_all_checks.sh [--skip-emulator] [--quick]
#   --skip-emulator  skip device install and tab stress
#   --quick          use the 100-tab fast stress instead of the 1,000-tab gate
# Exit: 0 = all checks passed, 1 = a check failed, 2 = usage/environment error.
set -euo pipefail

SKIP_EMULATOR=0 QUICK=0
for arg in "$@"; do case "$arg" in
    --skip-emulator) SKIP_EMULATOR=1 ;;
    --quick) QUICK=1 ;;
    -h|--help) sed -n '2,7p' "$0"; exit 0 ;;
    *) echo "unknown argument: $arg (see --help)" >&2; exit 2 ;;
esac; done

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
cd "$REPO_ROOT"

# ------------------------------------------------------------------ result table
RESULT_STATUS=(); RESULT_NAME=(); RESULT_DETAIL=()
record() { RESULT_STATUS+=("$1"); RESULT_NAME+=("$2"); RESULT_DETAIL+=("${3:-}"); }
pass() { record PASS "$1" "${2:-}"; }
fail() { record FAIL "$1" "${2:-}"; }
skip() { record SKIP "$1" "${2:-}"; }
LAST_CHECK_OK=0
run_logged() { # <check name> <log file> <command...>
    local name="$1" log="$2"; shift 2
    mkdir -p "$(dirname "$log")"
    if "$@" 2>&1 | tee "$log"; then pass "$name" "$log"; LAST_CHECK_OK=1
    else fail "$name" "$log"; LAST_CHECK_OK=0; fi
}
finish() {
    local failures=0 i
    echo; echo "==================== VERIFICATION SUMMARY ===================="
    printf '%-6s %-36s %s\n' STATUS CHECK DETAIL
    for i in "${!RESULT_STATUS[@]}"; do
        printf '%-6s %-36s %s\n' "${RESULT_STATUS[$i]}" "${RESULT_NAME[$i]}" "${RESULT_DETAIL[$i]}"
        if [ "${RESULT_STATUS[$i]}" = FAIL ]; then failures=$((failures + 1)); fi
    done
    echo "=============================================================="
    if [ "$failures" -ne 0 ]; then echo "RESULT: FAIL ($failures check(s) failed)"; exit 1; fi
    echo "RESULT: PASS"
    exit 0
}

# --------------------------------------------------------------- environment
echo "== Environment =="
if [ -z "${JAVA_HOME:-}" ] || [ ! -d "${JAVA_HOME:-}" ]; then
    echo "ERROR: JAVA_HOME is not set or does not exist (JDK 21 is required)." >&2
    exit 2
fi
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
ANDROID_HOME="${ANDROID_HOME:-${LOCALAPPDATA:-$HOME/AppData/Local}/Android/Sdk}"
if [ ! -d "$ANDROID_HOME" ]; then
    echo "ERROR: Android SDK not found at $ANDROID_HOME (set ANDROID_HOME)." >&2
    exit 2
fi
export ANDROID_HOME ANDROID_SDK_ROOT="$ANDROID_HOME"

JAVA_LINE="$(java -version 2>&1 | head -1 || true)"
JAVA_MAJOR="$(printf '%s\n' "$JAVA_LINE" | sed -n 's/.*version "\([0-9][0-9]*\).*/\1/p')"
echo "$JAVA_LINE"
echo "JAVA_HOME=$JAVA_HOME"
echo "ANDROID_HOME=$ANDROID_HOME"
if [ "$JAVA_MAJOR" = "21" ]; then
    pass "JAVA_HOME is JDK 21" "$JAVA_LINE"
else
    fail "JAVA_HOME is JDK 21" "${JAVA_LINE:-java not runnable} (major=${JAVA_MAJOR:-unknown})"
fi
pass "ANDROID_HOME exists" "$ANDROID_HOME"

LOG_DIR="$REPO_ROOT/build/verify"
mkdir -p "$LOG_DIR"

# --------------------------------------------------------------- gradle/builds
echo; echo "== Gradle =="
# Pick the wrapper for the host OS: gradlew.bat under Git Bash/MSYS/Cygwin (Windows),
# the POSIX gradlew script on Linux/macOS.
case "$(uname -s 2>/dev/null || echo unknown)" in
    MINGW*|MSYS*|CYGWIN*) GRADLEW="./gradlew.bat" ;;
    *) if [ -x "./gradlew" ]; then GRADLEW="./gradlew"; else GRADLEW="./gradlew.bat"; fi ;;
esac
echo "GRADLEW=$GRADLEW"
run_logged "gradlew --version" "$LOG_DIR/gradle-version.log" "$GRADLEW" --version
echo; echo "== Unit tests and builds =="
run_logged "unit tests (testDebugUnitTest)" "$LOG_DIR/unit-tests.log" \
    "$GRADLEW" testDebugUnitTest --offline --console=plain
run_logged "assembleDebug + assembleRelease" "$LOG_DIR/assemble.log" \
    "$GRADLEW" :app:assembleDebug :app:assembleRelease --offline --console=plain

# ------------------------------------------------------- 16 KB page-size gate
echo; echo "== 16 KB page-size check =="
PYTHON=""
for candidate in python3 python; do
    if command -v "$candidate" > /dev/null 2>&1; then PYTHON="$candidate"; break; fi
done
echo "PYTHON=${PYTHON:-<none>}"
# Prefer the arm64-v8a split; without ABI splits the universal debug APK carries
# the same native libraries, so the ELF/ZIP alignment gate still applies.
SIXTEEN_KB_APK="$REPO_ROOT/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk"
if [ ! -f "$SIXTEEN_KB_APK" ]; then
    SIXTEEN_KB_APK="$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
fi
echo "SIXTEEN_KB_APK=$SIXTEEN_KB_APK"
if [ -z "$PYTHON" ]; then
    fail "16 KB page-size check" "neither python3 nor python found on PATH"
elif [ ! -f "$SIXTEEN_KB_APK" ]; then
    fail "16 KB page-size check" "no debug APK at $SIXTEEN_KB_APK"
else
    # Non-zero exit from the checker (any .so below 16 KB PT_LOAD/ZIP alignment)
    # fails the gate through run_logged.
    run_logged "16 KB page-size check" "$LOG_DIR/sixteen-kb.log" \
        "$PYTHON" "$REPO_ROOT/tools/verify/sixteen_kb_check.py" "$SIXTEEN_KB_APK"
fi

# ---------------------------------------------------------- aggregate test XML
echo; echo "== Unit test counts =="
mapfile -t XML_FILES < <(find . -path '*/build/test-results/testDebugUnitTest/*.xml' -print)
if [ "${#XML_FILES[@]}" -eq 0 ]; then
    fail "unit test counts" "no test XML found"
else
    TEST_RC=0
    TEST_SUMMARY="$(awk '
        function attr(line, key, s) {
            if (!match(line, key "=\"[0-9]+\"")) return -1
            s = substr(line, RSTART, RLENGTH); sub(key "=\"", "", s); sub("\"", "", s)
            return s + 0
        }
        /^<testsuite / {
            mod = FILENAME; sub(/\/build\/test-results\/.*/, "", mod)
            t = attr($0, "tests"); if (t < 0) next
            f = attr($0, "failures"); e = attr($0, "errors"); s = attr($0, "skipped")
            if (f < 0) f = 0; if (e < 0) e = 0; if (s < 0) s = 0
            if (!(mod in seen)) { seen[mod] = 1; order[++n] = mod }
            tests[mod] += t; fails[mod] += f; errs[mod] += e; skips[mod] += s
        }
        END {
            for (i = 1; i <= n; i++) {
                m = order[i]
                printf "%-10s tests=%-5d failures=%-3d errors=%-3d skipped=%d\n", m, tests[m], fails[m], errs[m], skips[m]
                tt += tests[m]; tf += fails[m]; te += errs[m]; ts += skips[m]
            }
            printf "%-10s tests=%-5d failures=%-3d errors=%-3d skipped=%d\n", "TOTAL", tt, tf, te, ts
            exit ((tf + te) > 0) ? 1 : 0
        }
    ' "${XML_FILES[@]}")" || TEST_RC=$?
    printf '%s\n' "$TEST_SUMMARY"
    TOTAL_LINE="$(printf '%s\n' "$TEST_SUMMARY" | sed -n 's/^TOTAL *//p')"
    if [ "$TEST_RC" -eq 0 ]; then
        pass "unit test counts" "${TOTAL_LINE:-TOTAL}"
    else
        fail "unit test counts" "failures/errors > 0 (${TOTAL_LINE:-TOTAL})"
    fi
fi

# ------------------------------------------------------------------ APK checks
echo; echo "== APK artifacts =="
DEBUG_APK="$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
RELEASE_APK=""
for candidate in "$REPO_ROOT"/app/build/outputs/apk/release/*.apk; do
    if [ -f "$candidate" ]; then RELEASE_APK="$candidate"; break; fi
done
BT="$(ls -d "$ANDROID_HOME"/build-tools/*/ 2>/dev/null | sort -V | tail -1 || true)"
BT="${BT%/}"
ZIPALIGN="$BT/zipalign.exe"
if [ ! -x "$ZIPALIGN" ]; then ZIPALIGN="$BT/zipalign"; fi

if [ -f "$DEBUG_APK" ] && [ -f "$BT/lib/apksigner.jar" ] \
        && java -jar "$BT/lib/apksigner.jar" verify --print-certs "$DEBUG_APK" \
            > "$LOG_DIR/apksigner-debug.log" 2>&1; then
    SIGNER="$(grep -m1 'certificate DN' "$LOG_DIR/apksigner-debug.log" || true)"
    pass "apksigner verify debug" "${SIGNER:-signature valid}"
else
    fail "apksigner verify debug" "$LOG_DIR/apksigner-debug.log (APK or apksigner.jar missing)"
fi

for apk in "$DEBUG_APK" "$RELEASE_APK"; do
    if [ -z "$apk" ] || [ ! -f "$apk" ]; then continue; fi
    name="$(basename "$apk")"
    if [ -x "$ZIPALIGN" ] && "$ZIPALIGN" -c -P 16 4 "$apk" > /dev/null 2>&1; then
        pass "zipalign -c -P 16 $name" "4-byte aligned, 16 KB .so"
    else
        fail "zipalign -c -P 16 $name" "not 16 KB aligned"
    fi
    HASH="$(sha256sum "$apk" | cut -d' ' -f1)"
    SIZE="$(wc -c < "$apk" | tr -d ' ')"
    pass "sha256 + size $name" "sha256=$HASH size=$SIZE"
done
if [ -z "$RELEASE_APK" ]; then fail "release APK exists" "no APK under app/build/outputs/apk/release"; fi

# -------------------------------------------------------------- emulator checks
echo; echo "== Emulator =="
if [ "$SKIP_EMULATOR" -eq 1 ]; then
    skip "emulator checks" "--skip-emulator"
else
    ADB="${ADB:-$ANDROID_HOME/platform-tools/adb.exe}"
    if [ ! -x "$ADB" ]; then ADB="$ANDROID_HOME/platform-tools/adb"; fi
    SERIAL="${SERIAL:-}"
    if [ -z "$SERIAL" ] && [ -x "$ADB" ]; then
        SERIAL="$("$ADB" devices | awk 'NR > 1 && $2 == "device" { print $1; exit }')"
    fi
    if [ -z "$SERIAL" ]; then
        fail "adb device" "no device/emulator in 'device' state"
    else
        pass "adb device" "$SERIAL"
        run_logged "install debug APK" "$LOG_DIR/install.log" \
            "$ADB" -s "$SERIAL" install -r -g "$DEBUG_APK"
        if [ "$LAST_CHECK_OK" -ne 1 ]; then
            skip "tab stress" "install failed"
        else
            if [ "$QUICK" -eq 1 ]; then COUNT=100; else COUNT=1000; fi
            STRESS_LOG="$LOG_DIR/stress-$COUNT.log"
            STRESS_RC=0
            ADB="$ADB" SERIAL="$SERIAL" bash "$REPO_ROOT/tools/stress/run_tab_stress.sh" \
                "$COUNT" fast 2>&1 | tee "$STRESS_LOG" || STRESS_RC=$?
            MARKERS="$(sed -n 's/.*external_check distinctMarkers=\([0-9]*\).*/\1/p' "$STRESS_LOG" | tail -1)"
            SUMMARY_LINE="$(grep 'summary' "$STRESS_LOG" | tail -1 || true)"
            if [ "$STRESS_RC" -ne 0 ]; then
                fail "tab stress ($COUNT fast)" "harness exit $STRESS_RC (timeout?)"
            elif [ "${MARKERS:-0}" -eq "$COUNT" ]; then
                pass "tab stress ($COUNT fast)" "$SUMMARY_LINE"
            else
                fail "tab stress ($COUNT fast)" "distinctMarkers=${MARKERS:-0} expected $COUNT"
            fi
            if [ -n "$SUMMARY_LINE" ]; then echo "summary: $SUMMARY_LINE"; fi
        fi
    fi
fi
finish
