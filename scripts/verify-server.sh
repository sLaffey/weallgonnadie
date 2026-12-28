#!/usr/bin/env bash
# Server acceptance check for WeAllGonnaDie.
# Round 1 starts a fresh dedicated server with default config, exercises
# /weallgonnadie commands, and verifies log outputs.
# Round 2 restarts the same world and config and checks that persisted config
# survives restart cleanly.
# Guarantees the Gradle client and server JVM have exited before returning.
set -u

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR" || exit 1

java_major_version() {
    local java_bin="$1"
    local version_line major
    [ -x "$java_bin" ] || return 1
    version_line="$("$java_bin" -version 2>&1 | head -n 1)" || return 1
    major="$(printf '%s\n' "$version_line" | sed -nE 's/.*version "([0-9]+).*/\1/p')"
    if [ "$major" = "1" ]; then
        major="$(printf '%s\n' "$version_line" | sed -nE 's/.*version "1\.([0-9]+).*/\1/p')"
    fi
    [ -n "$major" ] || return 1
    printf '%s\n' "$major"
}

resolve_java_home() {
    local candidate major java_bin resolved_bin
    if [ -n "${WEALLGONNADIE_JAVA_HOME:-}" ]; then
        java_bin="$WEALLGONNADIE_JAVA_HOME/bin/java"
        major="$(java_major_version "$java_bin" || true)"
        if [ -n "$major" ] && [ "$major" -ge 25 ]; then
            printf '%s\n' "$WEALLGONNADIE_JAVA_HOME"
            return 0
        fi
        echo "verify-server: WEALLGONNADIE_JAVA_HOME does not point to a Java 25+ installation: $WEALLGONNADIE_JAVA_HOME" >&2
        return 1
    fi

    if [ -n "${JAVA_HOME:-}" ]; then
        java_bin="$JAVA_HOME/bin/java"
        major="$(java_major_version "$java_bin" || true)"
        if [ -n "$major" ] && [ "$major" -ge 25 ]; then
            printf '%s\n' "$JAVA_HOME"
            return 0
        fi
    fi

    if command -v java >/dev/null 2>&1; then
        java_bin="$(command -v java)"
        major="$(java_major_version "$java_bin" || true)"
        if [ -n "$major" ] && [ "$major" -ge 25 ]; then
            resolved_bin="$(readlink -f "$java_bin" 2>/dev/null || printf '%s\n' "$java_bin")"
            candidate="$(cd "$(dirname "$resolved_bin")/.." && pwd)"
            printf '%s\n' "$candidate"
            return 0
        fi
    fi

    echo "verify-server: Java 25+ not found; set JAVA_HOME or WEALLGONNADIE_JAVA_HOME to a JDK 25+ installation" >&2
    return 1
}

JAVA_HOME_RESOLVED="$(resolve_java_home)" || exit 1
export JAVA_HOME="$JAVA_HOME_RESOLVED"
LOG="build/verify-server.log"
FIFO="${TMPDIR:-/tmp}/weallgonnadie-verify-$$.fifo"
GRADLE_PID=""
FD_OPEN=0
LOG_OFFSET=0
SECOND_ROUND_OFFSET=0
PROCESS_MATCH_MODE="project"

leftover_server_pids() {
    local pid cmd
    for pid in $(pgrep -f 'KnotServer' 2>/dev/null || true); do
        [ -r "/proc/$pid/cmdline" ] || continue
        cmd="$(tr '\0' ' ' < "/proc/$pid/cmdline" 2>/dev/null || true)"
        printf '%s' "$cmd" | grep -Fq 'KnotServer' || continue
        if [ "$PROCESS_MATCH_MODE" = "wide" ] \
                || printf '%s' "$cmd" | grep -Fq "$ROOT_DIR" \
                || printf '%s' "$cmd" | grep -Fq 'weallgonnadie'; then
            printf '%s\n' "$pid"
        fi
    done
}

verify_process_filter() {
    local pids
    pids="$(leftover_server_pids)"
    if [ -n "$pids" ]; then
        echo "verify-server: process filter self-check: project filter effective"
    else
        PROCESS_MATCH_MODE="wide"
        echo "verify-server: note: project filter self-check found no running server; falling back to wide match (any KnotServer process)"
        echo "verify-server: process filter self-check: fallback to wide match"
    fi
}

kill_leftover_servers() {
    local pid
    for pid in $(leftover_server_pids); do
        kill -TERM "$pid" 2>/dev/null || true
    done
    sleep 0.5
    for pid in $(leftover_server_pids); do
        kill -KILL "$pid" 2>/dev/null || true
    done
}

cleanup() {
    if [ "$FD_OPEN" -eq 1 ]; then
        exec 3>&- 2>/dev/null || true
        FD_OPEN=0
    fi
    rm -f "$FIFO"
    if [ -n "$GRADLE_PID" ] && kill -0 "$GRADLE_PID" 2>/dev/null; then
        kill -TERM -- "-$GRADLE_PID" 2>/dev/null || kill -TERM "$GRADLE_PID" 2>/dev/null || true
        for _ in $(seq 1 40); do
            kill -0 "$GRADLE_PID" 2>/dev/null || break
            sleep 0.25
        done
        if kill -0 "$GRADLE_PID" 2>/dev/null; then
            kill -KILL -- "-$GRADLE_PID" 2>/dev/null || kill -KILL "$GRADLE_PID" 2>/dev/null || true
        fi
        wait "$GRADLE_PID" 2>/dev/null || true
    fi
    kill_leftover_servers
}
trap cleanup EXIT

mkdir -p build run
printf 'eula=true\n' > run/eula.txt

# Round 1: fresh world and default config.
rm -rf run/world run/config/weallgonnadie.json run/config/weallgonnadie.json.broken
: > "$LOG"

if ! command -v setsid >/dev/null 2>&1; then
    echo "verify-server: setsid is required" >&2
    exit 1
fi

wait_for_log() {
    local pattern="$1"
    local timeout_seconds="$2"
    local deadline=$((SECONDS + timeout_seconds))
    while [ "$SECONDS" -lt "$deadline" ]; do
        if tail -c +$((LOG_OFFSET + 1)) "$LOG" 2>/dev/null | grep -Eq "$pattern"; then
            return 0
        fi
        if ! kill -0 "$GRADLE_PID" 2>/dev/null; then
            return 1
        fi
        sleep 0.5
    done
    return 1
}

send_command() {
    local command="$1"
    printf '%s\n' "$command" >&3
}

fail() {
    echo "verify-server: FAIL: $1" >&2
    echo "---- $LOG (tail) ----" >&2
    tail -n 60 "$LOG" >&2 || true
    exit 1
}

start_server() {
    LOG_OFFSET=$(wc -c < "$LOG")
    rm -f "$FIFO"
    mkfifo "$FIFO"
    setsid ./gradlew runServer --console=plain < "$FIFO" >> "$LOG" 2>&1 &
    GRADLE_PID=$!
    exec 3>"$FIFO"
    FD_OPEN=1
    rm -f "$FIFO"
}

stop_server() {
    send_command "stop"
    exec 3>&-
    FD_OPEN=0

    for _ in $(seq 1 240); do
        kill -0 "$GRADLE_PID" 2>/dev/null || break
        sleep 0.5
    done
    if kill -0 "$GRADLE_PID" 2>/dev/null; then
        fail "server did not stop after /stop"
    fi
    wait "$GRADLE_PID" 2>/dev/null || true
    GRADLE_PID=""
    kill_leftover_servers
    sleep 0.5
}

echo "verify-server: starting server (fresh world)..."
start_server
if ! wait_for_log 'Done \([0-9.]+s\)! For help, type "help"' 240; then
    fail "server did not become ready"
fi
verify_process_filter

echo "verify-server: /weallgonnadie status"
send_command "weallgonnadie status"
wait_for_log 'weallgonnadie 状态:.*enabled=true.*death_link' 60 || fail "default status output missing"

echo "verify-server: /weallgonnadie mode shared_health"
send_command "weallgonnadie mode shared_health"
wait_for_log 'weallgonnadie\.mode 已设置为 .*shared_health' 60 || fail "mode output missing"

echo "verify-server: /weallgonnadie set broadcastMessages false"
send_command "weallgonnadie set broadcastMessages false"
wait_for_log 'weallgonnadie\.broadcastMessages 已设置为 false' 60 || fail "broadcastMessages output missing"

echo "verify-server: /weallgonnadie status (after updates)"
send_command "weallgonnadie status"
wait_for_log 'weallgonnadie 状态:.*mode=.*shared_health' 60 || fail "updated status output missing"

echo "verify-server: stopping server"
stop_server

STATUS=0
check_log() {
    local description="$1"
    local pattern="$2"
    if ! grep -Eq "$pattern" "$LOG"; then
        echo "verify-server: CHECK FAILED: $description" >&2
        STATUS=1
    else
        echo "verify-server: ok: $description"
    fi
}

check_log "mod initialized" 'WeAllGonnaDie initialized'
if grep -Eq 'Mixin apply.*fail|InjectionError|Encountered an unexpected exception' "$LOG"; then
    echo "verify-server: CHECK FAILED: mixin/exception error in log" >&2
    STATUS=1
else
    echo "verify-server: ok: no mixin apply failure / InjectionError / unexpected exception"
fi
check_log "default status output" 'weallgonnadie 状态:.*enabled=true.*death_link'
check_log "mode set to shared_health" 'weallgonnadie\.mode 已设置为 .*shared_health'
check_log "broadcastMessages set to false" 'weallgonnadie\.broadcastMessages 已设置为 false'
check_log "updated status output" 'weallgonnadie 状态:.*mode=.*shared_health'

if [ "$STATUS" -ne 0 ]; then
    echo "verify-server: FAILED (see $LOG)" >&2
    exit 1
fi

# Round 2: restart existing world and config (kept intact).
echo "verify-server: starting server again (existing world)..."
start_server
SECOND_ROUND_OFFSET="$LOG_OFFSET"
if ! wait_for_log 'Done \([0-9.]+s\)! For help, type "help"' 240; then
    fail "second server start did not become ready"
fi

echo "verify-server: /weallgonnadie status (existing world)"
send_command "weallgonnadie status"
wait_for_log 'weallgonnadie 状态:.*mode=.*shared_health.*broadcastMessages=false' 60 || fail "second status output missing"

echo "verify-server: stopping server (existing world)"
stop_server

check_log_second() {
    local description="$1"
    local pattern="$2"
    if ! tail -c +$((SECOND_ROUND_OFFSET + 1)) "$LOG" | grep -Eq "$pattern"; then
        echo "verify-server: CHECK FAILED: $description (second start)" >&2
        STATUS=1
    else
        echo "verify-server: ok: $description (second start)"
    fi
}

STATUS=0
check_log_second "mod initialized" 'WeAllGonnaDie initialized'
if tail -c +$((SECOND_ROUND_OFFSET + 1)) "$LOG" | grep -Eq 'Mixin apply.*fail|InjectionError|Encountered an unexpected exception'; then
    echo "verify-server: CHECK FAILED: mixin/exception error in log (second start)" >&2
    STATUS=1
else
    echo "verify-server: ok: no mixin apply failure / InjectionError / unexpected exception (second start)"
fi
check_log_second "persisted mode=shared_health" 'weallgonnadie 状态:.*mode=.*shared_health'
check_log_second "persisted broadcastMessages=false" 'weallgonnadie 状态:.*broadcastMessages=false'

LEFTOVER_PIDS="$(leftover_server_pids)"
if [ -n "$LEFTOVER_PIDS" ]; then
    echo "verify-server: CHECK FAILED: leftover WeAllGonnaDie KnotServer process ($LEFTOVER_PIDS; filter=$PROCESS_MATCH_MODE)" >&2
    STATUS=1
else
    echo "verify-server: ok: no leftover server process (filter=$PROCESS_MATCH_MODE)"
fi

if [ "$STATUS" -ne 0 ]; then
    echo "verify-server: FAILED (see $LOG)" >&2
    exit 1
fi
echo "verify-server: PASS"
exit 0
