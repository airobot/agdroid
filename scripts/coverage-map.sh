#!/usr/bin/env bash
# Карта покрытия: JVM-тесты с JaCoCo, снимки экранов без готовых скриншотов, HTML в app/build/coverage-map/index.html.
set -euo pipefail
cd "$(dirname "$0")/.."
AGDROID_MAP_SHOTS=1 ./gradlew -q :app:cleanTestDebugUnitTest :app:testDebugUnitTest :app:createDebugUnitTestCoverageReport -Pcoverage
python3 scripts/coverage_map.py
