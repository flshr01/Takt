#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "$here/../.."
src=src/com/grewal/notgamemode
out=$(mktemp -d)
trap 'rm -r -- "$out"' EXIT
sed -n '/^class SharedPreferences/,$p' tests/regression/Prefs.kt | { echo 'package android.content'; cat; } > "$out/Prefs.kt"
source tests/kotlinc
kotlinc "$src"/{GameModeService,ThermalProfileTileService,ForegroundTracker,GamePrefs,DangerSession,Performance,ProfilePolicy,GpuPolicy,TouchFeatureManager,TouchBackend,TouchSession}.kt "$out/Prefs.kt" tests/foreground/{App,Usage,Permissions}.kt "$here"/*.kt -nowarn -d "$out/service.jar"
run_test "$out/service.jar" ProbeKt
