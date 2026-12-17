#!/usr/bin/env bash
# Use the repository's hooks (scripts/hooks): the JVM tests run before every commit that touches code.
set -euo pipefail
cd "$(dirname "$0")/.."
git config core.hooksPath scripts/hooks
echo "hooks: scripts/hooks (pre-commit runs the JVM tests)"
