#!/bin/bash
set -euo pipefail
module=$(realpath "${1:-$(dirname "$0")/../..}")
cd "$(dirname "$0")"
src="$module/src/com/grewal/notgamemode"
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
export TMPDIR="$out"
(cd "$src" && sha256sum DangerSession.kt DangerGuard.kt RecoveryRecord.kt)
source "$module/tests/kotlinc"
kotlinc -nowarn "$src"/{DangerSession,DangerGuard,RecoveryRecord}.kt stubs/*.kt Probe.kt -d "$out/danger.jar"
# The sensor reads must dispatch to the test extension, never to a real path.
javap -c -p -classpath "$out/danger.jar" 'com.grewal.notgamemode.DangerGuard$Companion' > "$out/code"
test "$(grep -c 'HardwareKt.readText' "$out/code")" = 2
run_test "$out/danger.jar" ProbeKt
