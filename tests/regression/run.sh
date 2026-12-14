#!/bin/bash
set -eo pipefail
root="$(cd -- "$(dirname "$0")" && pwd)"
module="${1:-$root/../..}"
module="$(realpath "$module")"
src="$module/src/com/grewal/notgamemode"
out=$(mktemp -d "${TMPDIR:-/tmp}/check-XXXXXXXX")
trap 'rm -r -- "$out"' EXIT
cd "$out"
cp "$src"/{ProfilePolicy,GpuPolicy,QualcommGpu,Performance,PerformanceController,DangerSession,RecoveryRecord,TouchSession,GamePrefs,TouchFeatureManager,SysfsTouchBackend,TouchBackend,ThermalProfile}.kt .
sha256sum *.kt >sources.sha256
echo "Test directory $out"
source "$root"/../kotlinc
kotlinc *.kt "$root"/{Test,Prefs,GpuPolicyTest,DangerTest,Power,Boost}.kt -d test.jar
run_test "test.jar" TestKt | tee checks.log
run_test "test.jar" GpuPolicyTestKt | tee gpu.log
run_test "test.jar" DangerTestKt | tee danger.log
