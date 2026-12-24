# Scree 아키텍처

## 시스템 개요

Scree는 **대상 애플리케이션 내부의 경량 수집기(`Target JVM`)**와 **별도 프로세스로 실행되는 로컬 수집·저장·분석·웹 서버(`scree-server`)**, 그리고 **실시간 웹 대시보드(`scree-ui`)**로 분리한 구조다.

> **절대 원칙**: Target JVM은 프로파일러 DB(SQLite)에 직접 쓰지 않으며, 브라우저 WebSocket도 직접 서빙하지 않는다. 측정 대상 MySQL 또한 프로파일러 저장소로 절대 공유하지 않는다.

```text
[Target Spring Boot App (Local / Isolated)]            [MySQL 8.4]
  ├── scree-spring-boot-starter                             │
  ├── scree-capture                                         │
  │    ├── HTTP Filter / Tx Listener / JDBC Proxy           │
  │    ├── SQL Normalizer (Fingerprint)                     │
  │    ├── Dynamic CaptureController (Start/Stop)           ├── Performance Schema
  │    ├── Local Control API (127.0.0.1 only)               │   (별도 연결 락 폴러)
  │    └── Async JSONL Writer (100~200ms 배치 flush)        │
  └──────────────────────────┬──────────────────────────────┘
                             ▼ (Local events.jsonl — 실시간 append)
                 [scree-server (Local CLI / HTTP + WS Server)]
                   ├── JsonlTailIngester (바이트 오프셋 실시간 Tail)
                   ├── SqliteCaptureStore (내장 SQLite WAL · ~/.scree/scree.db)
                   ├── scree-analyzer (Attribution, Lock, SQL/N+1, Compare)
                   ├── LiveTickAggregator (250~500ms 집계·배치)
                   ├── WebSocket Hub (/ws/captures/{id}/live)
                   ├── Control Proxy → Target App
                   └── REST API + Static SPA Hosting
                             ▼ (HTTP REST + WebSocket)
                 [scree-ui (React + TypeScript + Vite)]
```

## 모듈 책임과 의존 방향

의존성은 비순환 방향 그래프(DAG)를 유지한다. `scree-core`를 제외한 제품 모듈은 서로의 내부 구현에 결합하지 않으며, 테스트베드(`testbed`)에 의존하지 않는다.

| 모듈 | 책임 | 의존 경계 |
| --- | --- | --- |
| `scree-core` | 버전 지정 JSONL 이벤트 모델(`record`), SQL 정규화·Fingerprint 생성, 공통 메타·에러 타입 | 외부 프레임워크·Spring·JDBC 드라이버 의존성 없음 (순수 Java) |
| `scree-capture` | 요청·트랜잭션 컨텍스트, JDBC 래퍼, MySQL 세션 ID 조회, 락 폴러, 동적 `CaptureController`, lock-free 이벤트 버퍼·배치 flush JSONL Writer, 로컬 제어 엔드포인트 | `scree-core`에 의존. Analyzer/Server/SQLite에 의존하지 않는다. |
| `scree-spring-boot-starter` | `DataSource` 자동 래핑(`BeanPostProcessor`), `JdbcTransactionManager`·`JpaTransactionManager`(Hibernate/OSIV) 리스너 자동 연결, 설정 바인딩 및 로컬 안전 가드 | `scree-capture`와 Spring Boot AutoConfigure에 의존 |
| `scree-analyzer` | JSONL/이벤트 스트림 파싱, Lease 복원, 배타적 시간 분해, 세션·락 상관관계, SQL/N+1 핫스팟 집계, Before-After 비교, Perfetto 내보내기 | `scree-core`에 의존. Spring·Connector/J 없이 동작한다. |
| `scree-server` | 로컬 실행 CLI(`scree serve`), `events.jsonl` 실시간 Tail Ingest, 내장 SQLite WAL 저장·인덱싱(Repository 추상화), WebSocket Live Tick 브로드캐스트, 분석/비교 REST API, 대상 앱 제어 프록시, `scree-ui` 정적 서빙 | `scree-core`, `scree-analyzer`에 의존 |
| `scree-ui` | React + TypeScript + Vite 기반 전용 웹 대시보드(Capture Control + Live Mode, Overview, Pool Timeline, Lock View, SQL Hotspots, Compare) | `scree-server` REST/WebSocket 계약에만 의존 |
| `testbed` | 실제 Spring Boot(JDBC + JPA/Hibernate/OSIV)·HikariCP·MySQL 8.4 통합 검증 및 부하/오버헤드 실험 앱 | 필요한 제품 모듈 사용. 제품 코드는 Testbed에 의존하지 않는다. |

모듈은 해당 책임을 구현하는 Phase 시점에 순차적으로 도입한다.

## JDBC 및 JPA/OSIV 경계

```text
Application (Controller / Service / Repository)
  → Spring Transaction Manager (JdbcTransactionManager | JpaTransactionManager)
  → Hibernate Session / Optional OSIV Interceptor
  → Optional LazyConnectionDataSourceProxy
  → Scree Instrumented DataSource
  → HikariDataSource
  → MySQL Connector/J
  → MySQL Server
```

- **획득과 대여 경계**: 획득 API 호출 시작과 완료를 구분하고 성공할 때만 Lease를 발급한다. JDBC 실행·커밋·롤백·`close()` 시작과 완료를 따로 잰다. 완전한 Lease의 점유 경계는 계측 DataSource 획득 성공 시점부터 첫 성공 위임 `close()` 완료까지다. HikariCP 내부 `ConcurrentBag`의 borrow/requite 시점과는 미세한 차이가 있을 수 있으며 이를 숨기지 않는다.
- **JPA / OSIV 관측**: `JpaTransactionManager`도 `TransactionExecutionListener`를 지원하므로 트랜잭션 경계를 관측할 수 있다. OSIV 활성화 상태에서 트랜잭션 종료 이후에도 `EntityManager`가 커넥션을 유지하거나 지연 로딩을 수행하는 구간은 `transactionId`가 비어 있는 상태의 동일 `leaseId` 활동 또는 `NON_JDBC_RESIDUAL` 구간으로 자연스럽게 드러난다.
- **소유권과 컨텍스트**: `leaseId`는 연결 래퍼가 소유하며 획득 시점의 `acquiredRequestId`/`acquiredTransactionId`를 보존한다. 요청·트랜잭션 컨텍스트에만 제한적으로 `ThreadLocal`을 사용하고 예외 경로에서도 이전 값을 복구하거나 제거한다. 물리 세션 ID(`mysqlConnectionId`)는 여러 Lease에 걸쳐 재사용된다.

## 시간, 배타적 분해와 분석 원칙

- **단조 시계**: 같은 JVM의 경과 시간은 `System.nanoTime()` 차분으로 계산한다. Wall clock(`utcAnchor`)은 외부 관측(MySQL 락 폴링, 사용자 시간 표기)을 연결하는 보조 앵커이며, 서로 다른 프로세스의 `nanoTime`을 직접 비교하지 않는다.
- **비동기 순서 중립성**: 유한 큐 기반 비동기 기록을 허용하므로 JSONL 줄 순서로 인과를 추론하지 않고 `startOffsetNanos`, `endOffsetNanos`, 식별자(`leaseId`, `requestId`, `transactionId`)로 재구성한다.
- **배타적 시간 분해**: 완전한 Lease는 중복 없는 구간으로 분할되며 각 구간의 합은 Lease 점유 시간과 일치해야 한다. 기본 분류는 `JDBC_EXECUTE`, `JDBC_COMMIT_ROLLBACK`, `JDBC_OTHER`, `NON_JDBC_RESIDUAL`, `UNKNOWN`이며, 향후 외부 I/O 계측이 명시적으로 추가될 때만 `EXTERNAL_IO_OBSERVED`를 귀속한다.
- **SQL 정규화와 N+1**: `PreparedStatement` 준비 시점 또는 `Statement` 실행 시점에 SQL 문자열에서 리터럴과 `IN (...)` 목록을 치환해 `sqlFingerprint`(해시)와 `sqlTemplate`(정규화 문자열)을 산출한다. 동일 요청/Lease 내에서 같은 `sqlFingerprint`가 반복 호출되면 N+1 의심 후보로 집계한다.

## MySQL 락 관측

- 별도 모니터링 연결로 Performance Schema의 `data_lock_waits`, `data_locks`, `threads`를 주기적으로 조회한다.
- `threads.THREAD_ID`와 `PROCESSLIST_ID`(`mysqlConnectionId`)를 구분해 관측 서버, 물리 세션, Lease 시간 구간이 일치할 때만 Blocker/Waiter를 Lease에 매핑한다.
- 폴링 자체의 시작·종료 시각과 소요 시간을 메타 이벤트(`LOCK_POLL_SAMPLE`)로 남겨, 폴링 간격 사이의 미관측 공백(blind spot)과 모호한 매핑(`AMBIGUOUS`)을 숨기지 않는다.
- 락 관측은 독립 근거로 보존하며 JDBC 호출의 경과 시간에서 추정 락 시간을 임의로 차감하지 않는다. [MySQL 8.4 Performance Schema Lock Tables](https://dev.mysql.com/doc/refman/8.4/en/performance-schema-lock-tables.html)

## 실시간 스트리밍, 저장 및 실패 격리

- **2단계 배칭 파이프라인**: Target JVM은 100~200ms(또는 256건) 단위로 `events.jsonl`에 배치 flush한다. `scree-server`의 `JsonlTailIngester`가 새 줄을 읽어 SQLite WAL에 배치 트랜잭션으로 적재하고, 동시에 `LiveTickAggregator`가 250~500ms 단위 요약·배치(`LIVE_TICK`)를 WebSocket으로 브로드캐스트한다.
- **내장 SQLite WAL 단독 소유**: `scree-server`만 `~/.scree/scree.db`에 접근한다. WAL 모드에서 단일 Writer 스레드의 배치 쓰기와 웹 UI의 다중 읽기 조회가 블로킹 없이 병행된다. 추후 PostgreSQL 등으로 교체할 수 있도록 저장 계층은 `CaptureStore` 인터페이스 뒤로 추상화한다.
- **동적 세션 교체**: `CaptureController`가 `AtomicReference<CaptureSession>`으로 현재 활성 캡처 세션을 관리한다. 비활성(`IDLE`) 상태에서는 `InstrumentedDataSource`가 얇은 null/상태 체크만으로 즉시 위임해 평상시 오버헤드를 최소화한다.
- **Hot Path 경합 최소화**: JDBC 호출 경로에서는 전역 `synchronized` 락을 배제하고 `AtomicLong`/`LongAdder`와 경합이 낮은 유한 큐 + 타입드 이벤트 `record`를 사용한다.
- **실패 격리**: 큐 드롭, Writer 오류, WebSocket 느린 클라이언트, 종료 drain 타임아웃, 미반납 Lease가 발생해도 원래 JDBC 호출 결과·예외·정리 동작을 절대 변경하지 않으며, 결함 사실은 `CAPTURE_END`와 분석 리포트의 완전성 배지(`COMPLETE`/`INCOMPLETE`)로 노출한다.
- **로컬 제어 보안 가드**: 캡처 Start/Stop 제어 엔드포인트는 기본 비활성 상태이며, 명시적으로 활성화하더라도 `localhost`/`127.0.0.1`/`::1` 요청만 허용하도록 제한한다.

## 상세 설계 및 결정 문서

| 문서 | 다루는 내용 |
| --- | --- |
| [시스템 설계](design/system-design.md) | 컴포넌트·시퀀스·상태 다이어그램, 실시간 Tail/SQLite WAL/WebSocket 설계, 동시성/오버헤드, 시간 분해·락 매핑·SQL 정규화 알고리즘 |
| [ERD 및 데이터 모델](design/erd-and-data-model.md) | 논리 ERD, 물리 SQLite WAL DDL·인덱스 설계, JSONL 이벤트 스키마 v2, 로컬 파일/DB 이중 보관 레이아웃 |
| [API 계약](design/api-contract.md) | 대상 앱 로컬 제어 API, `scree-server` 분석·비교 REST API, WebSocket 라이브 스트리밍 계약 |
| [웹 UI/UX 설계](design/ui-ux-design.md) | 디자인 시스템, 정보 구조(IA), Live Mode UX, 6개 핵심 화면 와이어프레임, Canvas 2D 타임라인 및 프론트엔드 구조 |
| [ADR 0002](decisions/0002-lease-observation.md) | Slice 1 JDBC Lease 관측, 무왕복 세션 ID 조회, 캡처 종료 결정 |
| [ADR 0003](decisions/0003-expanded-mvp-web-ui.md) | 로컬 독립 실행형 웹 UI 및 확대 MVP 채택 배경과 트레이드오프 |
| [ADR 0004](decisions/0004-realtime-streaming-and-sqlite-wal.md) | 내장 SQLite WAL 단독 소유 및 2단계 WebSocket 실시간 스트리밍 파이프라인 채택 근거 |
| [Phase 0 설명 글](guides/phase-00-architecture-and-design.md) | 아키텍처 핵심 개념, 설계 트레이드오프, 설계 진화 기록 및 기술 블로그 추천 주제 |
