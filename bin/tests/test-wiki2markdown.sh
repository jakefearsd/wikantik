#!/usr/bin/env bash
# Runs bin/tests/test_wiki2markdown.py (the pytest suite for bin/wiki2markdown.py). Not stubbed, but it needs
# pytest: when python3 cannot import it this script runs `pip install --user pytest`, which reaches the network.
# Usage: bin/tests/test-wiki2markdown.sh   Exit status is pytest's.
set -euo pipefail
cd "$(dirname "$0")/../.."
if ! python3 -c 'import pytest' 2>/dev/null; then
  python3 -m pip install --quiet --user pytest
fi
exec python3 -m pytest -q bin/tests/test_wiki2markdown.py
