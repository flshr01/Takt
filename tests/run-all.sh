#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -r -- "$work"' EXIT
export TMPDIR="$work"
for suite in regression foreground service danger gpu touch; do
    echo "=== $suite"
    bash "tests/$suite/run.sh"
done
echo "=== detector"
bash tests/regression/detector.sh
