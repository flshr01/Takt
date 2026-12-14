#!/bin/bash
set -eo pipefail
root="$(cd -- "$(dirname "$0")" && pwd)"
module="${1:-$root/../..}"
module="$(realpath "$module")"
src="$module/src/com/grewal/notgamemode"
out=$(mktemp -d "${TMPDIR:-/tmp}/detection-XXXXXXXX")
trap 'rm -r -- "$out"' EXIT
cd "$out"
cp "$src"/ThermalProfile.kt .
sha256sum *.kt >sources.sha256
echo "Test directory $out"
source "$root"/../kotlinc
kotlinc ThermalProfile.kt "$root"/{Detector,Packages,FakeContext,FakeLog}.kt -d test.jar
run_test "test.jar" DetectorKt | tee checks.log
