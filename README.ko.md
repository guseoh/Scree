<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/brand/scree-banner-dark.svg">
    <img src="assets/brand/scree-banner-light.svg" width="760" alt="Scree — 실시간 JDBC · JPA 커넥션 프로파일러">
  </picture>
</p>

<p align="center"><b>커넥션을 점유하는 매 밀리초가 어디에 쓰였는지 정확히 확인하세요.</b></p>

<p align="center">
  <a href="https://github.com/guseoh/Scree/actions/workflows/ci.yml"><img src="https://github.com/guseoh/Scree/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
  <img src="https://img.shields.io/badge/Java-25-536b75" alt="Java 25">
  <img src="https://img.shields.io/badge/Spring%20Boot-4.1-478458" alt="Spring Boot 4.1">
  <img src="https://img.shields.io/badge/MySQL-8.4-4479a1" alt="MySQL 8.4">
  <img src="https://img.shields.io/badge/PostgreSQL-16%2B-336791" alt="PostgreSQL">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache%202.0-64748b" alt="Apache 2.0 License"></a>
</p>

<p align="center">
  <a href="README.md">English</a> ·
  <a href="#아키텍처">아키텍처</a> ·
  <a href="#주요-화면-및-기능">주요 화면</a> ·
  <a href="#빠른-시작">빠른 시작</a> ·
  <a href="#cli-및-ci-회귀-게이트">CLI · CI 게이트</a> ·
  <a href="#벤치마크-및-테스트">벤치마크</a>
</p>

<br>

<p align="center">
  <img src="assets/screenshots/timeline-inspector.png" width="100%" alt="Scree 풀 타임라인 — 미니맵 스크러버, 외부 HTTP I/O 원인 분해, Call-Site가 포함된 Lease 인스펙터">
</p>

**Scree**는 Spring Boot, HikariCP, MySQL 8.4, PostgreSQL 환경을 위한 **로컬 독립 실행형 실시간 JDBC · JPA 커넥션 프로파일러**입니다. 별도 APM 서버 구축이나 도메인 코드 수정 없이 단기 윈도우 캡처만으로 개별 커넥션 대여(Lease)를 HTTP 라우트, Spring 트랜잭션(JDBC / JPA / OSIV / `REQUIRES_NEW`), 외부 HTTP 호출(`RestTemplate` / `RestClient`), 슬로우 Lease 호출 위치(`Call Site`), 정규화 SQL 핫스팟, 실시간 DB 락 대기와 연결해 진단합니다.

---

## 왜 Scree인가?

기존 커넥션 풀 메트릭은 스레드가 대기 중이라는 사실만 보여줄 뿐, **이미 점유된 커넥션이 왜 반환되지 않는지**는 설명하지 못합니다.

- 체크아웃 트랜잭션이 **InnoDB / PostgreSQL 행 락**을 잡은 채 외부 결제 API 응답을 255 ms 동안 기다리고 있지는 않은가?
- 단일 커넥션 Lease 안에서 Hibernate가 **JPA N+1** 반복 쿼리를 쏟아내고 있지는 않은가?
- **OSIV (`open-in-view`)** 때문에 트랜잭션 `COMMIT` 이후에도 물리 커넥션이 계속 묶여 있지는 않은가?
- **Root Blocker**를 유발한 정확한 Java 메서드(`Call Site`)와 SQL 템플릿은 무엇인가?

Scree는 PawCycle Commerce의 실제 부하 테스트 병목 추적 경험에서 출발했습니다: [커넥션 풀 포화](https://github.com/guseoh/pawcycle-commerce/issues/314), [Checkout 지연](https://github.com/guseoh/pawcycle-commerce/issues/333), [InnoDB 락 관측](https://github.com/guseoh/pawcycle-commerce/pull/104).

---

## 아키텍처

대상 Spring Boot JVM은 프로파일러 DB(SQLite)에 직접 쓰거나 브라우저 WebSocket을 서빙하지 않으며, 측정 대상 데이터베이스 역시 프로파일러 저장소로 절대 공유하지 않습니다. 모든 인덱싱·원인 분해·락 매핑·실시간 스트리밍은 별도 프로세스인 `scree-server`에서 처리합니다.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/architecture/scree-architecture-dark.png">
    <img src="assets/architecture/scree-architecture.png" width="100%" alt="Scree 시스템 아키텍처 다이어그램">
  </picture>
</p>

| 모듈 | 역할 |
| --- | --- |
| **`scree-spring-boot-starter`** | 단일/멀티 `DataSource`(Primary · Read Replica, `LazyConnectionDataSourceProxy` 하위 경계 보존), Spring 트랜잭션 매니저, `RestTemplate`/`RestClient.Builder`에 도메인 코드 수정 없이 자동 부착 |
| **`scree-capture`** | Lock-Free CAS 세션 상태머신, 비-리플렉션 구체 JDBC 래퍼, 0-RTT 세션 ID 조회(`JdbcConnection.getId()` / `PGConnection.getBackendPID()`), 50ms 이상 슬로우 Lease `StackWalker` Call-Site 추출, 전용 읽기 전용 MySQL/PostgreSQL 락 폴러 |
| **`events.jsonl` (Schema v2)** | 단일 백그라운드 스레드가 배치 플러시하는 Append-Only 이벤트 로그. 오프라인 CLI 분석, CI 게이트, 웹 UI 드래그&드롭 가져오기에 그대로 재사용 가능 |
| **`scree-server` (`:19420`)** | Embedded Tomcat 11 기반 로컬 서버. `events.jsonl` 바이트 오프셋 Tail, SQLite WAL(`~/.scree/scree.db`) 스트리밍 적재, REST + 300ms WebSocket `LIVE_TICK` 브로드캐스트, Perfetto JSON 및 Markdown 리포트 내보내기 |
| **`scree-ui`** | React 19 + TypeScript + Canvas 2D 대시보드. True Black 다크 모드 / 라이트 모드 및 즉시 `한/EN` 언어 전환 지원 |

---

## 주요 화면 및 기능

### 1. 개요 대시보드 & 100% 배타적 시간 분해
Sweep-line 분할 엔진이 커넥션 점유 시간을 `JDBC_EXECUTE`, `JDBC_COMMIT_ROLLBACK`, `JDBC_OTHER`, `EXTERNAL_IO_OBSERVED`, `NON_JDBC_RESIDUAL`, `UNKNOWN`으로 중복 없이 분해해 **합계 정확 일치(`slicesSum == leaseDuration`)**를 보장합니다.

<img src="assets/screenshots/overview.png" width="100%" alt="Scree 개요 대시보드">

### 2. Canvas 2D 풀 타임라인, 미니맵 스크러버 & Lease 인스펙터
물리 DB 세션별 커넥션 점유 흐름을 60fps Canvas 2D로 시각화합니다. 42px **미니맵 스크러버**, `#lease / 라우트` 강조 검색, 멀티 풀 필터(Primary / Replica), 키보드 단축키(`W/S` 줌 · `A/D` 이동 · `0` 초기화 · `Esc` 닫기)를 지원하며, 막대 클릭 시 우측 3-탭 **Lease 인스펙터**에서 `CALL SITE`, 시간순 SQL·외부 HTTP 호출, 락 근거를 즉시 확인합니다.

<img src="assets/screenshots/timeline-inspector.png" width="100%" alt="Scree 풀 타임라인 및 Lease 인스펙터">

### 3. 락 경합 그래프 — Root Blocker & 데드락 순환 탐지
전용 읽기 전용 락 폴러가 MySQL `performance_schema.data_lock_waits` 또는 PostgreSQL `pg_blocking_pids()` / `pg_locks`를 활성 Lease와 상관분석해 **Root Blocker**를 강조하고 **데드락 순환**을 탐지합니다. `POLL_GAP` 미관측 공백과 `AMBIGUOUS` / `UNMATCHED` 상태도 숨기지 않고 표시합니다.

<img src="assets/screenshots/locks.png" width="100%" alt="Scree 락 경합 그래프">

### 4. SQL 핫스팟 & JPA N+1 탐색기
바인드 리터럴을 마스킹한 정규화 SQL Fingerprint(`NORMALIZED`, `HASH_ONLY`, `OFF`) 기준으로 누적 시간·실행 횟수·P95 지연·Lease당 최대 반복 횟수를 집계해 JPA N+1 쿼리를 민감정보 노출 없이 식별합니다.

<img src="assets/screenshots/sql-hotspots.png" width="100%" alt="Scree SQL 핫스팟 및 N+1 탐색기">

### 5. Before-After 정량 비교 & Markdown 리포트 내보내기
튜닝 전후 두 캡처의 P95 획득 대기·점유 시간·획득 실패·락 대기·N+1·OSIV 증감(Δ), 배타적 시간 비중 변화, 라우트·SQL Diff를 정량 대조하고 GitHub PR에 바로 붙여넣을 수 있는 Markdown(`.md`) 리포트로 내려받습니다.

<img src="assets/screenshots/compare.png" width="100%" alt="Scree 전후 정량 비교">

---

## 빠른 시작

**JDK 25**와 **Node 22**(내장 UI 빌드용)가 필요합니다.

### 1. 소스 빌드 및 1클릭 데모 체험 (대상 앱 없이 즉시 체험)

```powershell
git clone https://github.com/guseoh/Scree.git
cd Scree

# React UI 번들 빌드
cd ui; npm ci; npm run build; cd ..

# 전체 모듈 빌드, ~/.m2 스타터 배포, 독립 CLI 패키징
.\gradlew.bat --no-daemon publishToMavenLocal :server:installDist

# 로컬 Scree 서버 실행 (http://127.0.0.1:19420)
.\server\build\install\scree\bin\scree.bat serve
```

> Linux / macOS에서는 `./gradlew` 및 `./server/build/install/scree/bin/scree serve`를 사용합니다.

브라우저에서 **`http://127.0.0.1:19420/captures`**에 접속해 **`샘플 불러오기`**를 누르면 실제 체크아웃 튜닝 전/후 시나리오(InnoDB 행 락, 트랜잭션 내부 255ms 외부 HTTP 결제 호출, JPA N+1, OSIV 연장, Call-Site)가 SQLite WAL에 즉시 적재됩니다. 기존 `events.jsonl` 파일을 화면에 드래그&드롭해 가져올 수도 있습니다.

### 2. Spring Boot 앱 부착

```groovy
repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    implementation 'io.github.guseoh.scree:scree-spring-boot-starter:0.1.0-SNAPSHOT'
}
```

```properties
# application-scree.properties (루프백 전용 · prod/production 프로파일 활성 시 자동 차단)
scree.control.enabled=true
scree.captures.dir=${user.home}/.scree/captures

# jdbc:mysql:(Performance Schema) 및 jdbc:postgresql:(pg_locks / pg_blocking_pids) 자동 감지
scree.lock-polling.enabled=true
```

---

## CLI 및 CI 회귀 게이트

독립 실행 `scree` CLI는 웹 서버 없이도 `events.jsonl` 파일을 오프라인 분석·비교하고 CI 파이프라인에서 커넥션 풀 성능 회귀를 자동 차단합니다.

```bash
# 1. 단일 캡처 Markdown 리포트 생성
scree analyze before.jsonl --format md --output report.md

# 2. Before-After 비교 Markdown 리포트 생성 (PR 코멘트용)
scree compare before.jsonl after.jsonl --format md --output diff.md

# 3. CI 회귀 게이트 (임계치 초과 시 exit code 1 반환)
scree check capture.jsonl \
  --max-p95-wait-ms 20 \
  --max-p95-hold-ms 100 \
  --max-failed-acquires 0 \
  --max-n-plus-one 0 \
  --max-osiv 0 \
  --max-lock-waits 0 \
  --require-complete
```

---

## 벤치마크 및 테스트

### 정식 JMH 마이크로벤치마크 (`:starter:runJmh`)

**OpenJDK 25.0.4** + **JMH 1.37** 환경(HikariCP + H2, `getConnection → prepareStatement → executeQuery → close` 전체 사이클 평균 소요 시간):

| 측정 모드 | 평균 소요 시간 (µs/op) | Baseline 대비 Δ | 비고 |
| --- | ---: | ---: | --- |
| `baseline_rawHikari` | **1.259 ± 0.417** | — | 미계측 `HikariDataSource` |
| `scree_idle` | **1.258 ± 0.462** | **~0.00 µs** | 단일 volatile null 체크, 0 할당 |
| `scree_capturing_hashOnly` | **11.790 ± 7.712** | +10.53 µs | Lock-Free 링 버퍼 + SQL 해시 |
| `scree_capturing_normalized` | **12.166 ± 9.592** | +10.91 µs | Lock-Free 링 버퍼 + SQL 정규화 |

### 테스트 및 실험 실행 명령

```powershell
# 전체 Java 단위·HTTP/WS·멀티풀·PostgreSQL·100k 이벤트 스케일 테스트
.\gradlew.bat --no-daemon build

# 프론트엔드 타입체크 · Vitest 단위 테스트(12/12) · 프로덕션 빌드
cd ui; npm run typecheck; npm test; npm run build; cd ..

# 정식 JMH 벤치마크 실행
.\gradlew.bat --no-daemon :starter:runJmh

# 실제 MySQL 8.4.9 InnoDB Testcontainers 통합 테스트 (Docker 필요)
.\gradlew.bat --no-daemon :testbed:integrationTest
```

---

## 문서

- [아키텍처](docs/architecture.md) · [제품 명세](docs/development/SPEC.md) · [로드맵](docs/development/ROADMAP.md) · [진행 현황](docs/development/STATUS.md)
- 상세 설계: [시스템 설계](docs/design/system-design.md) · [ERD 및 데이터 모델](docs/design/erd-and-data-model.md) · [API · WS 계약](docs/design/api-contract.md) · [UI/UX 설계](docs/design/ui-ux-design.md)
- 실험 및 실전 가이드: [실험 재현 가이드](experiments/README.md) · [PawCycle 부착 가이드](experiments/pawcycle-integration.md)

## 라이선스

[Apache License, Version 2.0](LICENSE)을 따릅니다.
