<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/brand/scree-banner-dark.svg">
    <img src="assets/brand/scree-banner-light.svg" width="760" alt="Scree — JDBC 커넥션 프로파일러">
  </picture>
</p>

<p align="center"><b>커넥션을 점유하는 동안 어디에 시간이 쓰였는지 확인하세요.</b></p>

<p align="center">
  <a href="https://github.com/guseoh/Scree/actions/workflows/ci.yml"><img src="https://github.com/guseoh/Scree/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
  <img src="https://img.shields.io/badge/Java-25-536b75" alt="Java 25">
  <img src="https://img.shields.io/badge/Spring%20Boot-4.1-478458" alt="Spring Boot 4.1">
  <img src="https://img.shields.io/badge/MySQL-8.4-4479a1" alt="MySQL 8.4">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache%202.0-64748b" alt="Apache 2.0 License"></a>
</p>

<p align="center">
  <a href="README.md">English</a> · <a href="docs/architecture.md">아키텍처</a> · <a href="docs/development/ROADMAP.md">로드맵</a> · <a href="results/phase-06.md">벤치마크</a>
</p>

Scree는 Spring Boot, HikariCP, MySQL 8.4 환경의 로컬/격리 부하 테스트를 위한 **로컬 독립 실행형 실시간 JDBC · JPA 커넥션 프로파일러**입니다. 별도 APM 서버나 도메인 코드 수정 없이 단기 윈도우 캡처만으로 개별 커넥션 대여(Lease) 구간을 HTTP 요청, Spring 트랜잭션(JDBC / JPA / OSIV / `REQUIRES_NEW`), 정규화 SQL 패턴, 관측된 InnoDB 락 경합과 연결해 진단합니다.

## 왜 Scree인가?

커넥션 풀 포화 지표는 요청이 대기하고 있다는 사실만 알려줄 뿐, 커넥션을 쥔 스레드가 그 시간 동안 무엇을 하고 있는지(InnoDB 행 락 대기인지, N+1 반복 쿼리인지, `@Transactional` 안의 외부 I/O인지, OSIV로 커밋 후에도 커넥션을 쥐고 있는지)까지 설명하지 못합니다.

Scree는 PawCycle Commerce의 실제 부하 테스트 분석 경험에서 출발했습니다: [커넥션 풀 포화](https://github.com/guseoh/pawcycle-commerce/issues/314), [Checkout 응답 지연](https://github.com/guseoh/pawcycle-commerce/issues/333), [InnoDB 락 관측](https://github.com/guseoh/pawcycle-commerce/pull/104).

## 주요 기능

- **도메인 코드 무변경 부착 (`scree-spring-boot-starter`).** `DataSource`를 자동 래핑(`LazyConnectionDataSourceProxy` 하위 경계 보존)하고 `JdbcTransactionManager` · `JpaTransactionManager`(Hibernate 7 / OSIV / `REQUIRES_NEW`)에 트랜잭션 리스너를 자동 연결합니다.
- **Lock-Free Hot Path & 동적 Start/Stop.** 리플렉션 없는 구체 JDBC 래퍼, 패킹 CAS 세션 상태머신, 루프백 전용 제어 API(기본 비활성 · `prod` 프로파일 자동 차단), `JdbcConnection.getId()` 기반 0-RTT MySQL 물리 세션 ID 조회를 제공합니다.
- **실시간 WebSocket 스트리밍 & 내장 SQLite WAL.** `scree-server`가 `events.jsonl`을 바이트 오프셋으로 실시간 Tail해 `~/.scree/scree.db`(WAL 모드)에 적재하고, 클라이언트별 유한 큐 백프레셔로 300ms 단위 `LIVE_TICK`을 브로드캐스트합니다.
- **배타적 시간 분해(Exclusive Temporal Attribution).** Sweep-line 분할로 `JDBC_EXECUTE`, `JDBC_COMMIT_ROLLBACK`, `JDBC_OTHER`, `NON_JDBC_RESIDUAL`, `UNKNOWN` 구간 합이 Lease 점유 시간과 정확히 일치하도록 보장합니다.
- **MySQL 8.4 락 경합 상관분석.** 별도 읽기 전용 모니터링 커넥션으로 `performance_schema.data_lock_waits` · `data_locks` · `threads`를 폴링해 Blocker ↔ Waiter와 Lease를 매핑하며, `POLL_GAP` 미관측 공백과 `AMBIGUOUS` / `UNMATCHED` 상태를 숨기지 않고 보존합니다.
- **6개 핵심 화면 웹 UI (`scree-ui`) + Perfetto 내보내기.** Live Capture Control, Overview, Canvas 2D Pool Slot Timeline(휠/브러시 줌 · 팬 · OSIV 점선 · 락 마커), Lock Graph, SQL Hotspots & N+1 탐지, Before-After Compare, Perfetto 보조 export를 제공합니다.

## 아키텍처

대상 JVM은 프로파일러 DB(SQLite)에 직접 쓰거나 브라우저 WebSocket을 서빙하지 않으며, 측정 대상 MySQL 역시 프로파일러 저장소로 절대 공유하지 않습니다.

```text
[Target Spring Boot App]                          [MySQL 8.4]
  scree-spring-boot-starter                            │
  └─ scree-capture (JDBC 래퍼 · Lock-Free 큐           ├─ performance_schema
                    SQL 정규화 · 락 폴러)              │  (별도 모니터링 연결)
          │ (배치 JSONL flush)
          ▼
    events.jsonl ──▶ [scree-server (Embedded Tomcat 11 · :19420)]
                       ├── JsonlTailIngester (바이트 오프셋 Tail)
                       ├── SqliteCaptureStore (WAL · ~/.scree/scree.db)
                       ├── scree-analyzer (시간 분해 · 락 매핑 · SQL/N+1 · Compare)
                       └── LiveTickAggregator + WebSocket Hub (/ws/captures/{id}/live)
                                   │ (REST + WS)
                                   ▼
                     [scree-ui (React 19 · TypeScript · Canvas 2D)]
```

## 빠른 시작

**JDK 25**와 **Node 22**(내장 UI 빌드용)가 필요합니다.

### 1. 소스 빌드 및 로컬 Maven 배포

```powershell
git clone https://github.com/guseoh/Scree.git
cd Scree

# React UI 번들 빌드 (scree-server 정적 리소스로 자동 포함)
cd ui; npm ci; npm run build; cd ..

# 전체 Java 모듈 빌드 및 ~/.m2 로컬 저장소 배포
.\gradlew.bat --no-daemon publishToMavenLocal build
```

Linux / macOS에서는 `.\gradlew.bat` 대신 `sh ./gradlew`를 사용합니다.

### 2. 대상 Spring Boot 앱에 부착 (로컬/격리 프로파일)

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
scree.lock-polling.enabled=true
```

### 3. 로컬 Scree 웹 서버 실행

Gradle로 바로 실행하거나, UI가 내장된 독립 실행 `scree` CLI 배포판을 생성해 실행할 수 있습니다.

```powershell
# 방법 A: Gradle 실행
.\gradlew.bat --no-daemon :server:runServer

# 방법 B: 독립 실행 CLI 배포판 생성 및 실행
.\gradlew.bat --no-daemon :server:installDist
.\server\build\install\scree\bin\scree.bat serve
```

브라우저에서 `http://127.0.0.1:19420`에 접속해 부하 테스트 중 캡처를 Start/Stop하고, 라이브 타임라인과 튜닝 전후 Compare 리포트를 확인합니다.

## 구현 · 검증 현황 및 벤치마크

Phase 0~6 전 단계와 3차 Hardening 리팩터링이 `ubuntu-latest`(실제 MySQL 8.4.9 Testcontainers 통합 테스트 포함)와 `windows-latest` CI에서 모두 검증되었습니다.

| Phase | 목표 및 산출물 | 상태 | 검증 결과 및 해설 글 |
| --- | --- | --- | --- |
| Phase 0 | 전체 아키텍처, SQLite WAL ERD, REST/WS · UI 설계 확정 | 검증 완료 | [해설 글](docs/guides/phase-00-architecture-and-design.md) |
| Phase 1 | `scree-core` 스키마 v2, SQL 정규화, Lock-Free 캡처, 동적 Start/Stop | 검증 완료 | [검증 결과](results/phase-01.md) · [해설 글](docs/guides/phase-01-jdbc-capture-and-lockfree.md) |
| Phase 2 | `JsonlTailIngester`, SQLite WAL 저장소, 배타적 시간 분해, SQL/N+1, Compare | 검증 완료 | [검증 결과](results/phase-02.md) · [해설 글](docs/guides/phase-02-storage-and-attribution.md) |
| Phase 3 | MySQL 8.4 Performance Schema 락 폴러 및 Lease 상관분석 | 검증 완료 | [검증 결과](results/phase-03.md) · [해설 글](docs/guides/phase-03-mysql-lock-correlation.md) |
| Phase 4 | Embedded Tomcat REST + WebSocket Live Tick + 6화면 Canvas 2D UI | 검증 완료 | [검증 결과](results/phase-04.md) · [해설 글](docs/guides/phase-04-realtime-streaming-and-ui.md) |
| Phase 5 | `scree-spring-boot-starter`, `JpaTransactionManager`, Hibernate/OSIV, `REQUIRES_NEW` | 검증 완료 | [검증 결과](results/phase-05.md) · [해설 글](docs/guides/phase-05-spring-starter-and-osiv.md) |
| Phase 6 | 자체 오버헤드 벤치마크, 5대 병목 Before-After 실험, Maven 로컬 배포 | 검증 완료 | [검증 결과](results/phase-06.md) · [해설 글](docs/guides/phase-06-experiments-and-benchmark.md) |

오버헤드 벤치마크 및 5대 병목 실험 재현([experiments/README.md](experiments/README.md), [results/phase-06.md](results/phase-06.md)):

```powershell
# 로컬 H2 + Hibernate 자체 오버헤드 벤치마크 & 4대 병목 Before-After 실험 (Docker 불필요)
.\experiments\run-experiments.ps1

# 실제 MySQL 8.4.9 InnoDB 통합 테스트 실행 (Docker 필요)
.\gradlew.bat --no-daemon :testbed:integrationTest
```

## 문서

- [아키텍처](docs/architecture.md) · [제품 계약](docs/development/SPEC.md) · [로드맵](docs/development/ROADMAP.md) · [개발 상태](docs/development/STATUS.md)
- 상세 설계: [시스템 설계](docs/design/system-design.md) · [ERD 및 데이터 모델](docs/design/erd-and-data-model.md) · [API/WS 계약](docs/design/api-contract.md) · [UI/UX 설계](docs/design/ui-ux-design.md)
- 실전 적용: [PawCycle 부착 플레이북](experiments/pawcycle-integration.md)

## 라이선스

[Apache License 2.0](LICENSE) 하에 배포됩니다.
