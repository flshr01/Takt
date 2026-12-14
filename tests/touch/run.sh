#!/usr/bin/env bash
# Run from this directory, passing a checked out or extracted Takt source root.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(realpath "${1:-$here/../..}")
tmp=$(mktemp -d)
trap 'rm -r -- "$tmp"' EXIT
export TMPDIR="$tmp"
cd "$tmp"
src="$root/src/com/grewal/notgamemode"
cp "$src"/{TouchBackend,TouchFeatureManager,SysfsTouchBackend,TouchSession,TouchRecovery,TouchTestView,ThermalProfile,ProfilePolicy,Performance,GpuPolicy}.kt .
cp "$here"/*.kt .
source "$root/tests/kotlinc"
kotlinc *.kt -d test.jar
run_test "test.jar" ProbeKt
