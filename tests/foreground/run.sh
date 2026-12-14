#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "$here/../.."
out=$(mktemp -d)
trap 'rm -r -- "$out"' EXIT
source tests/kotlinc
kotlinc src/com/grewal/notgamemode/ForegroundTracker.kt "$here"/*.kt -d "$out/tests.jar"
run_test "$out/tests.jar" ProbeKt
