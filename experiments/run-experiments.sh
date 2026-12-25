#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

echo "==> Running Scree Phase 6 self-overhead benchmark & 4 controlled bottleneck experiments..."
./gradlew --no-daemon :starter:test --tests "*ScreeOverheadBenchmarkTest" --rerun-tasks --info | \
  grep -E "(=== PHASE 6|\| Mode \||\| Baseline|\| Scree |\| Experiment \||\| Exp [1-4]|BUILD )" || true

if [[ "${1:-}" == "--mysql" ]]; then
  echo "==> Running real MySQL 8.4.9 Phase 6 experiments (requires Docker)..."
  ./gradlew --no-daemon :testbed:integrationTest --tests "*Phase6MysqlExperimentsTest" --rerun-tasks
fi
