# Phase 6 검증 결과 · 공학 실험 · 자체 오버헤드 벤치마크 · 실전 적용

## 환경 및 범위

- 기준 커밋: `d152133` (`main`, Phase 5 병합 후)
- 작업 브랜치: `feat/phase-6-experiments-and-benchmark`
- 로컬 환경: Windows PowerShell 5.1, OpenJDK Temurin 25.0.4.1, Gradle 9.5.1, Spring Boot 4.1.0 BOM, Hibernate ORM 7.4.1.Final, Apache Tomcat 11.0.22, H2 2.4.240
- 구현 범위:
  - 로컬 배포(`maven-publish`): `io.github.guseoh.scree:scree-core:0.1.0-SNAPSHOT`, `scree-capture:0.1.0-SNAPSHOT`, `scree-spring-boot-starter:0.1.0-SNAPSHOT` (`publishToMavenLocal` 지원)
  - 자체 오버헤드 벤치마크 & 4대 병목 Before-After 실험: `starter/src/test/java/io/github/guseoh/scree/starter/ScreeOverheadBenchmarkTest.java`
  - 실제 MySQL 8.4.9 (InnoDB) 3대 병목 Before-After 실험: `testbed/src/integrationTest/java/io/github/guseoh/scree/capture/Phase6MysqlExperimentsTest.java`
  - 재현 가이드·스크립트 및 PawCycle 실전 부착 플레이북: `experiments/README.md`, `experiments/run-experiments.ps1`, `experiments/run-experiments.sh`, `experiments/pawcycle-integration.md`

---

## 1. 자체 관측 오버헤드 벤치마크 (로컬 실측 · 교차 라운드 측정)

- 재현 명령: `.\gradlew.bat --no-daemon :starter:test --tests "*ScreeOverheadBenchmarkTest" --rerun-tasks --info`
- 조건: `HikariDataSource` (pool=4, H2 in-memory MySQL 모드), 3모드 사전 JIT 워밍업(각 1,500회) 후 **5라운드 × 500회 교차 실행(총 2,500회/모드, 라운드별 Baseline/IDLE 순서 교대)** (`getConnection` → `prepareStatement("SELECT ?")` → `executeQuery` → `close`), 캡처 버퍼 32,768.

| 모드 | P50 (µs) | P95 (µs) | P99 (µs) | 평균 (µs) | 처리량 (ops/s) | 드롭 / 완전성 |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| **Baseline (Raw HikariCP)** | 4.6 | 7.7 | 15.1 | 5.4 | 181,408 | — |
| **Scree IDLE (`active == null`)** | 5.2 | 9.5 | 15.6 | 6.0 | 164,189 | — (단일 volatile 읽기 후 즉시 위임, P50 +0.6µs) |
| **Scree CAPTURING (`NORMALIZED`)** | 42.7 | 77.9 | 115.9 | 52.6 | 18,930 | **0 dropped / `COMPLETE`** (전 라운드 전량 기록) |

### 해석 및 한계
- **평상시(`IDLE`) 오버헤드**: `CaptureController.current()` 단일 volatile 참조 확인만으로 원본 `HikariDataSource.getConnection()`에 즉시 위임하므로, 교차 측정 기준 Lease당 **+0.6µs(P50/평균)** 수준의 극소 오버헤드만 발생한다.
- **활성 캡처(`CAPTURING`, `NORMALIZED`) 오버헤드**: 인메모리 H2 기준 Lease 1건(획득·prepare·execute·close 4이벤트 + SQL 정규화 + SHA-256 + lock-free 큐 적재)당 평균 약 **+47.2µs**(P50 기준 **+38.1µs**)가 추가된다. 네트워크 RTT와 디스크 I/O가 포함된 실제 MySQL 8.4 트랜잭션(수 ms~수십 ms) 대비 **단기 윈도우 피크 진단 목적에서 허용 가능한 1~2% 미만 수준**이며, 큐 포화 시 블로킹 대신 드롭으로 애플리케이션 스레드를 보호한다.
- **오차 한계**: 단일 로컬 Windows 머신, 인메모리 H2 기반 마이크로 측정이며 OS 스케줄링에 따른 분산이 존재한다. (Hardening 4차에서 단일 순차 실행 시의 C2 JIT 순서 편향을 제거하기 위해 3모드 사전 워밍업 + 교차 라운드 측정으로 개선했다.)

---

## 2. 4대 병목 Before-After 실험 (로컬 실측 · Hibernate 7.4.1 + H2 2.4.240)

| 실험 | P95 Acquire Wait (ms) | P95 Lease Hold (ms) | 핵심 진단 지표 (Before → After) |
| --- | --- | --- | --- |
| **Exp 1 · 외부 I/O 트랜잭션 내부 vs 외부** (pool=2, 동시 4요청, 60ms 지연) | `99.35 → 2.53` (**-96.82 ms**) | `99.52 → 2.84` (**-96.68 ms**) | `NON_JDBC_RESIDUAL` `323.83 → 8.95 ms` (**-97.2%**) |
| **Exp 2 · JPA N+1 vs `JOIN FETCH`** (주문 8건, 9회 vs 1회 SQL) | `0.04 → 0.03` (-0.01 ms) | `43.51 → 6.61` (**-36.90 ms**) | N+1 의심 Lease `1 → 0` (`REMOVED_IN_TARGET`) |
| **Exp 3 · OSIV ON vs OFF + `JOIN FETCH`** (커밋 후 45ms 컨트롤러 작업) | `0.03 → 0.03` (0.00 ms) | `51.72 → 3.83` (**-47.89 ms**) | OSIV 연장 Lease `1 → 0` |
| **Exp 4 · 풀 크기 고갈 (Pool=1 vs Pool=4)** (동시 4요청, 35ms DB 작업) | `112.73 → 0.07` (**-112.66 ms**) | `39.26 → 41.80` (+2.54 ms) | Lease `4 → 4` (**Acquire Wait만 해소**, Lease Hold 불변) |

---

## 3. 참고 도구 비교

| 도구 | 관측 단위 | 배타적 Lease 시간 분해 | MySQL 락 ↔ Lease 매핑 | OSIV / `NON_JDBC_RESIDUAL` | 로컬 즉시 실행 / 비용 |
| --- | --- | --- | --- | --- | --- |
| **Scree** | HTTP · TX · 물리 세션 · Lease · SQL | **지원** (합계 불변식 + `UNKNOWN` 정직 표기) | **지원** (Performance Schema + `POLL_GAP` 보존) | **지원** (`AFTER_COMMIT` 이후 잔여/지연 로딩 구분) | 로컬 단일 프로세스 + SQLite WAL, 무료 |
| **P6Spy / datasource-proxy** | JDBC SQL 로그 | 미지원 (SQL 로그 중심) | 미지원 | 미지원 | 라이브러리 단독, 시각화/타임라인 없음 |
| **FlexyPool** | 풀 크기·획득 대기 메트릭 | 미지원 (집계 메트릭) | 미지원 | 미지원 | 메트릭 중심, 개별 Lease 타임라인 없음 |
| **Percona PMM** | DB 서버·쿼리·InnoDB 지표 | 미지원 (DB 측 관점) | DB 세션 수준 | 미지원 (앱 TX/OSIV 모름) | 별도 서버/에이전트 인프라 필요 |
| **Datadog / WhaTap APM** | 분산 트레이스 · 상시 운영 모니터링 | 일부 Span 분해 | 일부 DB 모니터링 연동 | 앱 수준 Span 추적 | 상용 SaaS/에이전트, 로컬 부하 실험 과중 |

---

## 4. 빌드 및 원격 CI 검증

- **로컬 검증**:
  - `.\gradlew.bat --no-daemon publishToMavenLocal build :testbed:compileIntegrationTestJava` — **`BUILD SUCCESSFUL in 1m 13s`** (`scree-core`, `scree-capture`, `scree-spring-boot-starter` 로컬 Maven 배포 + Java 단위/통합 테스트 **50건** 통과: `core` 7, `capture` 16, `analyzer` 10, `server` 7, `starter` 10).
  - 로컬 Docker 미기동으로 실제 MySQL 8.4.9 `:testbed:integrationTest`는 원격 CI에서 검증했다.
- **원격 CI (HEAD `bf13233`)**:
  - [CI Run 51758586396](https://github.com/guseoh/Scree/actions/runs/51758586396) — **모두 통과**
  - [Linux (`ubuntu-latest`)](https://github.com/guseoh/Scree/actions/runs/51758586396/job/160008162600): Node 22 UI `npm ci`·`typecheck`·`vitest`·`vite build` + 전체 Gradle 빌드 + Java 단위/통합 50건 + 실제 MySQL 8.4.9 `:testbed:integrationTest` **13건** (`TestbedMysqlTest` 10건 + `Phase6MysqlExperimentsTest` 3건: N+1 vs Fetch Join, InnoDB 핫 로우 락 300ms vs 10ms, 외부 I/O 내/외부) 통과 (1m 51s)
  - [Windows (`windows-latest`)](https://github.com/guseoh/Scree/actions/runs/51758586396/job/160008162235): Node 22 UI `npm ci`·`typecheck`·`vitest`·`vite build` + 전체 Gradle 빌드 + Java 단위/통합 50건 통과 (2m 10s)
