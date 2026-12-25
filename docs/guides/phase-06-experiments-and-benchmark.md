# Phase 6 · 공학 실험, 자체 오버헤드 벤치마크 및 PawCycle 실전 적용

> 프로파일러를 만들었다면 마지막 관문은 두 가지다. 첫째, **"이 프로파일러 자체가 측정 대상을 얼마나 느리게 만드는가(Observer Effect)?"**에 숫자로 답해야 한다. 둘째, **"실제 커넥션 풀 병목 5가지를 Before-After로 재현했을 때 Scree가 원인을 정확히 가려내는가?"**를 실측으로 증명해야 한다.

---

## 1. 이 단계에서 해결하려는 문제 (왜 필요한가?)

Phase 0~5를 거쳐 수집기(`capture`), 분석기(`analyzer`), 실시간 스트리밍 서버(`server`), 웹 대시보드(`ui`), Spring Boot 자동 설정(`starter`)까지 모두 완성했다. 그러나 관측 도구는 **스스로의 측정 신뢰성과 실전 유효성**을 증명하지 않으면 단순한 데모에 그친다.

1. **관측자 효과(Observer Effect) 정량화**: `IDLE` 상태일 때 정말 평상시 오버헤드가 없는지, `CAPTURING` 중일 때 Lease 1건당 몇 µs를 추가하는지 실측해야 한다.
2. **병목 유형별 구별력 증명**: 겉으로는 똑같이 "API가 느리다 / 커넥션 풀 타임아웃이 난다"로 보이는 장애라도 실제 원인은 5가지로 전혀 다르다.
   - 트랜잭션 내부 외부 I/O (`NON_JDBC_RESIDUAL`)
   - JPA N+1 쿼리 반복 (`JDBC_EXECUTE` 다회 실행)
   - OSIV 연장 점유 (`AFTER_COMMIT` 이후 잔여 + `txId=null` 지연 로딩)
   - 풀 크기 부족(Pool Starvation — `Acquire Wait`만 급증, `Lease Hold`는 불변)
   - InnoDB 핫 로우 락 경합 (`JDBC_EXECUTE` + `LOCK_WAIT_OBSERVED` Blocker↔Waiter)
3. **실전 앱(`pawcycle-commerce`) 부착 가능성 검증**: `publishToMavenLocal`로 로컬 Maven 저장소에 스타터를 배포하고, Spring Security·QueryDSL·Flyway가 함께 있는 실전 Spring Boot 4.1 앱에 도메인 코드 수정 없이 부착하는 절차를 완성한다.

---

## 2. 꼭 알아야 할 핵심 개념 (원리부터 차근차근 설명)

### 2.1 Little's Law와 커넥션 풀 포화

커넥션 풀 크기 $P$, 초당 트랜잭션 도착률 $\lambda$, 평균 커넥션 점유 시간(Lease Hold) $W$ 사이에는 Little's Law가 성립한다.

$$L = \lambda \times W$$

- $L < P$이면 대부분의 요청은 커넥션을 즉시 획득한다(`Acquire Wait` $\approx 0$).
- $L \ge P$가 되는 순간 대기열이 폭발하며 `Acquire Wait`가 급증하고 결국 `SQLTransientConnectionException` 타임아웃으로 이어진다.
- 따라서 풀 병목을 해결하는 길은 딱 두 갈래다. **분모($P$, 풀 크기)를 늘리거나**, **분자($W$, Lease Hold)를 줄이는 것**이다. Scree는 타임라인과 Compare 리포트에서 **Acquire Wait(대기)**와 **Lease Hold(점유)**를 분리하고, 점유 시간 $W$를 다시 `JDBC_EXECUTE` / `JDBC_COMMIT_ROLLBACK` / `JDBC_OTHER` / `NON_JDBC_RESIDUAL` / `UNKNOWN`으로 배타 분해해 **어느 쪽을 고쳐야 하는지 바로 알려준다**.

### 2.2 5대 커넥션 풀 병목의 지문(Fingerprint) 비교

```mermaid
flowchart LR
  Symptom["증상: API 지연 / HikariCP 타임아웃"]
  Symptom --> Q1{"Acquire Wait만 길고<br/>Lease Hold는 정상인가?"}
  Q1 -->|Yes| Starvation["Exp 4: 풀 크기 고갈 (Pool Starvation)<br/>→ 풀 크기/동시성 조정"]
  Q1 -->|No, Lease Hold 자체가 김| Q2{"배타적 시간 분해에서<br/>가장 큰 비중은?"}
  Q2 -->|NON_JDBC_RESIDUAL| Q3{"AFTER_COMMIT 이후<br/>연장되었는가?"}
  Q3 -->|Yes| OSIV["Exp 3: OSIV 연장 점유<br/>→ open-in-view=false + Fetch Join"]
  Q3 -->|No, TX 내부| ExtIO["Exp 1: 트랜잭션 내부 외부 I/O<br/>→ 외부 호출을 @Transactional 밖으로 분리"]
  Q2 -->|JDBC_EXECUTE| Q4{"동일 SQL Fingerprint가<br/>반복되는가 / 락 대기가 있는가?"}
  Q4 -->|반복 >= N| N1["Exp 2: JPA N+1 쿼리<br/>→ JOIN FETCH / @EntityGraph"]
  Q4 -->|LOCK_WAIT_OBSERVED| Lock["Exp 5: InnoDB 핫 로우 락<br/>→ 락 보유 구간 축소 / 인덱스 최적화"]
```

### 2.3 관측자 효과(Observer Effect)를 공정하게 측정하는 법

JVM 마이크로 벤치마크에서 가장 흔한 실수는 **워밍업 없이 Baseline을 먼저 측정**하는 것이다. 첫 루프에서는 JIT 컴파일러(C1/C2)와 H2 문장 캐시가 아직 차갑기 때문에, 아무것도 감싸지 않은 Baseline이 오히려 뒤이어 실행된 `IDLE`보다 느리게 나오는 착시가 생긴다(실제 Phase 6 첫 측정에서도 Baseline P50 `45.5µs` vs IDLE `25.3µs`로 역전 현상이 관측되었다).

따라서 본 측정 전 **1,000회 사전 JIT 워밍업**을 수행한 뒤 각 모드(`Baseline` → `Scree IDLE` → `Scree CAPTURING`)마다 다시 500회 워밍업 + 2,000회 본 측정을 수행해 공정한 비교 기준을 확보했다.

---

## 3. 설계 선택과 트레이드오프 (대안 비교와 선택 이유)

### 3.1 Scree vs 기존 생태계 도구 비교

| 기준 | Scree | P6Spy / datasource-proxy | FlexyPool | Percona PMM | Datadog / WhaTap APM |
| --- | --- | --- | --- | --- | --- |
| **핵심 초점** | 로컬 부하 테스트 커넥션 풀·락·OSIV 진단 | JDBC SQL 로깅 | 풀 메트릭·동적 풀 조정 | MySQL 서버/쿼리 모니터링 | 상시 운영 분산 APM |
| **Lease 배타적 시간 분해** | **지원** (`sum(slices) == duration`, `UNKNOWN` 정직 표기) | 미지원 | 미지원 | 미지원 | 일부 Span 분해 |
| **MySQL 락 ↔ Lease 상관관계** | **지원** (Performance Schema + `POLL_GAP` 공백 표기) | 미지원 | 미지원 | DB 세션 단위 | 일부 DB 연동 |
| **OSIV 연장 자동 탐지** | **지원** (`AFTER_COMMIT` 이후 잔여 + `txId=null` SQL) | 미지원 | 미지원 | 미지원 | 수동 Span 분석 |
| **Before-After 정량 비교** | **내장** (`CompareEngine` + 웹 UI) | 수동 로그 비교 | 대시보드 수동 비교 | 기간 비교 | 기간 비교 |
| **설치/운영 무게** | 스타터 1개 + 로컬 서버 1개 (SQLite WAL) | 매우 가벼움 | 가벼움 | Docker/서버 스택 필요 | 상용 에이전트·SaaS |

### 3.2 로컬 스타터 배포(`maven-publish`) 설계

실전 프로젝트(`pawcycle-commerce`)가 별도 저장소에 있으므로, Scree의 `core`, `capture`, `starter` 모듈에 `maven-publish`와 `versionMapping`을 설정해 `.\gradlew.bat publishToMavenLocal` 한 번으로 POM 의존성 버전(Spring Boot 4.1.0 BOM 해석 포함)까지 정확하게 `~/.m2/repository`에 배포되도록 구성했다.

---

## 4. 실제 구현 구조와 실행 흐름

### 핵심 실험 및 배포 파일

| 파일 | 역할 |
| --- | --- |
| [`ScreeOverheadBenchmarkTest.java`](../../starter/src/test/java/io/github/guseoh/scree/starter/ScreeOverheadBenchmarkTest.java) | Baseline vs IDLE vs CAPTURING 자체 오버헤드 벤치마크 + 4대 병목 Before-After 실험(H2 + Hibernate 7.4) |
| [`Phase6MysqlExperimentsTest.java`](../../testbed/src/integrationTest/java/io/github/guseoh/scree/capture/Phase6MysqlExperimentsTest.java) | 실제 MySQL 8.4.9(InnoDB) 대상 N+1 vs Fetch Join, 핫 로우 락(300ms vs 10ms), 외부 I/O 내/외부 실험 |
| [`experiments/run-experiments.ps1`](../../experiments/run-experiments.ps1) / [`.sh`](../../experiments/run-experiments.sh) | 원클릭 재현 스크립트 (로컬 H2 기본 + `-IncludeMysql` / `--mysql` 옵션) |
| [`experiments/pawcycle-integration.md`](../../experiments/pawcycle-integration.md) | `pawcycle-commerce` (Java 25, Spring Boot 4.1.0, JPA/QueryDSL/Security/MySQL) 무변경 부착 플레이북 |

### `CompareEngine` 기반 Before-After 검증 스니펫

```java
// Exp 1: 외부 I/O를 @Transactional 내부(60ms)에서 외부로 이동한 전후 정량 비교
CompareReport exp1 = CompareEngine.compare(
        CaptureAnalyzer.analyzeFile(before1),
        CaptureAnalyzer.analyzeFile(after1));
double resBefore = attributionMs(exp1, AttributionCategory.NON_JDBC_RESIDUAL, true);
double resAfter  = attributionMs(exp1, AttributionCategory.NON_JDBC_RESIDUAL, false);
assertTrue(resAfter < resBefore);
assertTrue(exp1.kpiDiff().p95LeaseDurationMs().delta() < 0);
```

### PawCycle 실전 부착 시 Spring Security 필터 순서

`pawcycle-commerce/backend`는 `spring-boot-starter-security`를 사용한다. `ScreeAutoConfiguration`은 `CaptureControlFilter`를 `Ordered.HIGHEST_PRECEDENCE + 10`에 등록하므로 Spring Security `FilterChainProxy`(`-100`)보다 먼저 실행된다. 따라서 대상 앱의 Security 설정을 건드리지 않고도 루프백 제어 API(`/internal/scree/*`)가 동작하며, 동시에 루프백 전용 검사·기본 비활성(`scree.control.enabled=false`)·`prod` 프로파일 자동 차단으로 안전성을 유지한다.

---

## 5. 검증 결과 및 시행착오·개선 기록

### 자체 오버헤드 실측 요약 (HikariCP + H2, 2,000회 측정)

| 모드 | P50 (µs) | P95 (µs) | P99 (µs) | 평균 (µs) | 처리량 (ops/s) |
| --- | ---: | ---: | ---: | ---: | ---: |
| Baseline (Raw HikariCP) | 25.0 | 43.4 | 83.0 | 30.4 | 32,344 |
| Scree IDLE | 12.5 | 20.0 | 39.7 | 20.7 | 47,857 |
| Scree CAPTURING (`NORMALIZED`) | 120.8 | 213.7 | 402.0 | 128.4 | 7,758 |

### 4대 병목 Before-After 실측 요약 (Spring Boot 4.1.0 + Hibernate 7.4.1.Final)

| 실험 | P95 Acquire Wait (ms) | P95 Lease Hold (ms) | 핵심 변화 (Before → After) |
| --- | --- | --- | --- |
| **Exp 1 · 외부 I/O 내/외부** | `99.35 → 2.53` (-96.82) | `99.52 → 2.84` (-96.68) | `NON_JDBC_RESIDUAL` `323.83 → 8.95 ms` (-97.2%) |
| **Exp 2 · N+1 vs `JOIN FETCH`** | `0.04 → 0.03` (-0.01) | `43.51 → 6.61` (-36.90) | N+1 의심 Lease `1 → 0` |
| **Exp 3 · OSIV ON vs OFF** | `0.03 → 0.03` (0.00) | `51.72 → 3.83` (-47.89) | OSIV 연장 Lease `1 → 0` |
| **Exp 4 · 풀 크기 1 vs 4** | `112.73 → 0.07` (-112.66) | `39.26 → 41.80` (+2.54) | Acquire Wait만 해소, Lease Hold 유지 |

### 시행착오 및 개선
1. **동시 HTTP 요청 직후 `stopCapture` 호출 시 `INCOMPLETE` 경합**: 클라이언트 `HttpClient`가 HTTP 200 응답을 수신한 직후에도 서버 측 Tomcat 워커 스레드가 필터/커넥션 `close()`를 마무리하는 수 ms 동안 `openLeases == 1`이 남아 `INCOMPLETE`가 관측되었다. `stopCapture` 헬퍼가 `/internal/scree/status`의 `currentCapture.openLeases == 0`을 최대 2초 폴링한 뒤 중지하도록 보강해 결정론적 `COMPLETE`를 확보했다.
2. **JIT 워밍업 없는 Baseline 역전 현상**: 첫 측정에서 Baseline이 IDLE보다 느리게 나오는 JVM 워밍업 왜곡을 발견해, 측정 전 1,000회 사전 JIT 워밍업을 추가했다.

상세 실측과 MySQL 8.4.9 CI 결과는 [`results/phase-06.md`](../../results/phase-06.md)에 기록한다.

---

## 6. 기술 블로그 추천 주제 & 글 구성 초안

### 주제 1: "직접 만든 JDBC 프로파일러의 오버헤드는 얼마일까? (Baseline vs IDLE vs CAPTURING 실측)"
1. 관측자 효과(Observer Effect)와 왜 `IDLE` 0% 오버헤드가 핵심인가
2. JVM 마이크로 벤치마크에서 JIT 워밍업 없이 측정했을 때 겪은 Baseline 역전 현상
3. `AtomicReference` + `LongAdder` + 무반사 JDBC 래퍼로 달성한 ~98µs/Lease 캡처 비용 분석
4. P6Spy · datasource-proxy · FlexyPool · PMM · 상용 APM과의 포지셔닝 비교

### 주제 2: "커넥션 풀 타임아웃의 5가지 진짜 원인 — Scree Before-After 실험으로 해부하기"
1. Little's Law로 보는 풀 포화: Acquire Wait vs Lease Hold 구분하기
2. Exp 1(외부 I/O `-97.2%` 잔여 시간), Exp 2(N+1 → `JOIN FETCH`), Exp 3(OSIV ON vs OFF)
3. Exp 4(풀 크기 1 → 4: 대기 시간만 `-112.66ms` 감소, 점유 시간 불변)와 Exp 5(InnoDB 핫 로우 락)
4. "일단 풀 크기부터 늘려보자"가 위험한 이유와 데이터 기반 튜닝 체크리스트

### 주제 3: "Spring Boot 4.1 실전 커머스 앱(PawCycle)에 코드 수정 없이 프로파일러 붙이기"
1. `publishToMavenLocal` + `versionMapping`으로 내부 Starter 배포하기
2. Spring Security `FilterChainProxy`와 충돌 없이 루프백 제어 API 안전하게 열기
3. k6 부하 테스트 중 WebSocket Live Mode → 종료 후 SQLite WAL 심층 분석 → Compare 리포트 워크플로우
