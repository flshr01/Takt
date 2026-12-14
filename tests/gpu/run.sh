#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "${1:-$here/../..}"
src=src/com/grewal/notgamemode
out=$(mktemp -d)
trap 'rm -r -- "$out"' EXIT
core=("$src"/{ProfilePolicy,GpuPolicy,QualcommGpu,Performance,PerformanceController,GamePrefs,TouchFeatureManager,SysfsTouchBackend,TouchBackend,ThermalProfile}.kt)
source tests/kotlinc
kotlinc "${core[@]}" tests/regression/{Prefs,Power}.kt "$here"/{RecoveryTest,BoostProbe}.kt -d "$out/probe.jar"
run_test "$out/probe.jar" RecoveryTestKt
