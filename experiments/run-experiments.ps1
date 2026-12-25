param(
    [switch]$IncludeMysql
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

Write-Host "==> Running Scree Phase 6 self-overhead benchmark & 4 controlled bottleneck experiments (H2 + Hibernate 7.4)..."
.\gradlew.bat --no-daemon :starter:test --tests "*ScreeOverheadBenchmarkTest" --rerun-tasks --info |
    Select-String -Pattern "(=== PHASE 6|\| Mode \||\| Baseline|\| Scree |\| Experiment \||\| Exp [1-4]|BUILD )"

if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

if ($IncludeMysql) {
    Write-Host "==> Running real MySQL 8.4.9 Phase 6 experiments (requires Docker)..."
    .\gradlew.bat --no-daemon :testbed:integrationTest --tests "*Phase6MysqlExperimentsTest" --rerun-tasks
    exit $LASTEXITCODE
}
