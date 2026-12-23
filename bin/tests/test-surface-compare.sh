#!/usr/bin/env bash
# Runs bin/tests/test_surface_compare.py (bin/surface-compare.py against stub servers on 127.0.0.1).
# Usage: bin/tests/test-surface-compare.sh   Exit status is unittest's.
set -euo pipefail
cd "$(dirname "$0")/../.."
exec python3 -B -m unittest bin/tests/test_surface_compare.py
