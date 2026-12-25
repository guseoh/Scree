# Scree 공학 실험 및 벤치마크 재현 가이드

이 디렉터리는 Scree의 자체 관측 오버헤드 벤치마크, 5대 커넥션 풀 병목 Before-After 실험, 그리고 실전 Spring Boot 앱(`pawcycle-commerce`) 부착 절차를 재현 가능하게 유지한다.

## 실험 목록

| 구분 | 실험 내용 | 실행 대상 | Docker 필요 여부 |
| --- | --- | --- | --- |
| **JMH** | 정식 JMH 마이크로벤치마크 (`Baseline` vs `IDLE` vs `HASH_ONLY` vs `NORMALIZED`) | `:starter:runJmh` (`ScreeJmhBenchmark`) | 불필요 (HikariCP + H2) |
| **Bench 0** | Scree 자체 오버헤드 (`Baseline` vs `IDLE` vs `CAPTURING`) | `:starter:test` (`ScreeOverheadBenchmarkTest`) | 불필요 (HikariCP + H2) |
| **Exp 1** | 트랜잭션 내부 vs 외부 I/O (`NON_JDBC_RESIDUAL` 비교) | `:starter:test` & `:testbed:integrationTest` | 선택 (H2 / MySQL 8.4.9) |
| **Exp 2** | JPA N+1 vs `JOIN FETCH` (`SqlDiff` `REMOVED_IN_TARGET`) | `:starter:test` & `:testbed:integrationTest` | 선택 (H2 / MySQL 8.4.9) |
| **Exp 3** | OSIV ON vs OFF + `JOIN FETCH` (`osivExtendedLeases`) | `:starter:test` & `:testbed:integrationTest` | 선택 (H2 / MySQL 8.4.9) |
| **Exp 4** | 풀 크기 고갈 (`maximum-pool-size=1` vs `4`, Acquire Wait Δ) | `:starter:test` (`ScreeOverheadBenchmarkTest`) | 불필요 (HikariCP + H2) |
| **Exp 5** | InnoDB 핫 로우 락 경합 (`FOR UPDATE` 300ms vs 10ms) | `:testbed:integrationTest` (`Phase6MysqlExperimentsTest`) | 필요 (MySQL 8.4.9) |

## 재현 명령

### Windows PowerShell
```powershell
# 1. 로컬 오버헤드 벤치마크 + 4대 병목 Before-After 실험 (Docker 불필요)
.\experiments\run-experiments.ps1

# 2. 실제 MySQL 8.4.9 (Testcontainers) 실험까지 포함 실행 (Docker 실행 필요)
.\experiments\run-experiments.ps1 -IncludeMysql
```

### Linux / macOS
```bash
# 1. 로컬 오버헤드 벤치마크 + 4대 병목 Before-After 실험
./experiments/run-experiments.sh

# 2. 실제 MySQL 8.4.9 (Testcontainers) 실험까지 포함 실행
./experiments/run-experiments.sh --mysql
```

## 로컬 웹 대시보드(`scree-server` + `scree-ui`)로 탐색하기

```powershell
# 1. 대상 앱에 스타터 로컬 배포
.\gradlew.bat --no-daemon publishToMavenLocal

# 2. 로컬 Scree 웹 서버 기동 (기본 http://127.0.0.1:19420)
.\gradlew.bat --no-daemon :server:runServer
```

실전 적용(PawCycle 부착) 절차는 [`pawcycle-integration.md`](pawcycle-integration.md)를, 최신 실측 수치는 [`results/phase-06.md`](../results/phase-06.md)를 참조한다.
