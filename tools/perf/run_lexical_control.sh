#!/usr/bin/env bash
set -euo pipefail

SERIAL="${ANDROID_SERIAL:-192.168.1.104:36791}"
TARGET_PACKAGE="it.luigiscialpi.chatstat"
TEST_RUNNER="it.luigiscialpi.chatstat.test/androidx.test.runner.AndroidJUnitRunner"
LOG_DIR="tools/perf/logs"
mkdir -p "$LOG_DIR"
PERFTRACE_CAPTURE=""
PERFTRACE_SUMMARY="$LOG_DIR/whatstat-lexical-control-perftrace.log"

previous_timeout="$(adb -s "$SERIAL" shell settings get system screen_off_timeout | tr -d '\r')"
if [[ ! "$previous_timeout" =~ ^[0-9]+$ ]]; then
    printf 'Invalid screen timeout: %s\n' "$previous_timeout" >&2
    exit 1
fi

restore_screen_timeout() {
    adb -s "$SERIAL" shell settings put system screen_off_timeout "$previous_timeout" >/dev/null
}
trap restore_screen_timeout EXIT

run_instrumentation() {
    local output logger_pid
    adb -s "$SERIAL" logcat -T 1 -v time -s System.out:I > "$PERFTRACE_CAPTURE" 2>&1 &
    logger_pid=$!
    sleep 1
    if ! output="$(adb -s "$SERIAL" shell am instrument "$@")"; then
        kill "$logger_pid" 2>/dev/null || true
        wait "$logger_pid" 2>/dev/null || true
        printf '%s\n' "$output"
        exit 1
    fi
    kill "$logger_pid" 2>/dev/null || true
    wait "$logger_pid" 2>/dev/null || true
    printf '%s\n' "$output"
    if [[ "$output" != *"OK (1 test)"* || "$output" != *"INSTRUMENTATION_CODE: -1"* ]]; then
        printf 'Instrumentation failed; run not counted\n' >&2
        exit 1
    fi
}

record_metric() {
    local label="$1"
    local metric
    metric="$(awk -v needle="ChatStatPerf: buildLexicalDeltaStream $label " 'index($0, needle) { last=$0 } END { print last }' "$PERFTRACE_CAPTURE")"
    if [[ -z "$metric" ]]; then
        printf 'Missing PerfTrace metric for %s\n' "$label" >&2
        exit 1
    fi
    printf 'PerfTrace: %s\n' "$metric"
    printf '%s\n' "$metric" >> "$PERFTRACE_SUMMARY"
}

adb -s "$SERIAL" get-state >/dev/null
adb -s "$SERIAL" shell settings put system screen_off_timeout 1800000

for iteration in 1 2 3; do
    for mode in A B; do
        run_id="${mode}${iteration}"
        log_file="$LOG_DIR/whatstat-lexical-control-${run_id}.log"
        PERFTRACE_CAPTURE="$LOG_DIR/whatstat-lexical-control-perftrace-${run_id}.log"
        {
            printf 'run=%s\nhost_time=%s\nserial=%s\n' "$run_id" "$(date '+%Y-%m-%d %H:%M:%S %Z')" "$SERIAL"
            adb -s "$SERIAL" shell input keyevent 224
            adb -s "$SERIAL" shell cmd statusbar collapse
            adb -s "$SERIAL" shell input keyevent 3
            sleep 2

            power_dump="$(adb -s "$SERIAL" shell dumpsys power)"
            wakefulness_line="$(printf '%s\n' "$power_dump" | awk '/mWakefulness=/ && !found { print; found=1 }')"
            printf '%s\n' "$wakefulness_line"
            if [[ "$power_dump" != *"mWakefulness=Awake"* ]]; then
                printf 'Display did not wake before %s\n' "$run_id" >&2
                exit 1
            fi
            display_dump="$(adb -s "$SERIAL" shell dumpsys display)"
            display_info="$(printf '%s\n' "$display_dump" | awk '/DisplayDeviceInfo/ && !found { line=$0; found=1 } END { print line }')"
            printf 'display=%s\n' "$(printf '%s\n' "$display_info" | sed -E 's/.*state ([A-Z]+), committedState.*/\1/')"
            if [[ "$display_info" != *"state ON,"* ]]; then
                printf 'Display is not on before %s\n' "$run_id" >&2
                exit 1
            fi

            window_dump="$(adb -s "$SERIAL" shell dumpsys window)"
            focus="$(printf '%s\n' "$window_dump" | awk '/mCurrentFocus=/ && !found { print; found=1 }')"
            printf 'foreground=%s\n' "$focus"
            if [[ "$focus" != *launcher* ]]; then
                printf 'Launcher is not foreground before %s\n' "$run_id" >&2
                exit 1
            fi
            overlays="$(adb -s "$SERIAL" shell dumpsys window | rg 'ty=2038|TYPE_APPLICATION_OVERLAY' || true)"
            if [[ -n "$overlays" ]]; then
                printf 'Overlay windows are active before %s:\n%s\n' "$run_id" "$overlays" >&2
                exit 1
            fi

            thermal_dump=""
            thermal_status=""
            for attempt in $(seq 1 60); do
                thermal_dump="$(adb -s "$SERIAL" shell dumpsys thermalservice)"
                thermal_status="$(printf '%s\n' "$thermal_dump" | awk -F ': ' '/Thermal Status:/ && !found { status=$2; found=1 } END { print status }' | tr -d '\r')"
                if [[ "$thermal_status" == "0" ]]; then
                    break
                fi
                sleep 5
            done
            if [[ "$thermal_status" != "0" ]]; then
                printf 'Thermal status is %s before %s; run skipped\n' "$thermal_status" "$run_id" >&2
                printf '%s\n' "$thermal_dump"
                exit 1
            fi
            printf 'thermal_status=%s\n' "$thermal_status"
            printf '%s\n' "$thermal_dump" | sed -n '/Cached temperatures:/,/HAL Ready:/p; /Current temperatures from HAL:/,/Current cooling devices:/p'

            adb -s "$SERIAL" shell am force-stop "$TARGET_PACKAGE"
            if [[ "$mode" == "A" ]]; then
                run_instrumentation -w -r \
                    -e class it.luigiscialpi.chatstat.perf.MessageDaoPerfTest#measuresCurrentDaoMethodsOnMediumAndLargeDatabases \
                    -e schema root -e dataset L -e lexicalOnly true -e workerLimit 1 -e runLabel "$run_id" \
                    "$TEST_RUNNER"
                record_metric "root-L-$run_id"
            else
                run_instrumentation -w -r \
                    -e class it.luigiscialpi.chatstat.perf.MessageDaoPerfTest#measuresLexicalWorkerCountsOnLargeDatabase \
                    -e workerLimit 1 -e runLabel "$run_id" \
                    "$TEST_RUNNER"
                record_metric "root-L-workers-1-$run_id"
            fi
        } 2>&1 | tee "$log_file"
    done
done
