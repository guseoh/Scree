# Scree 시스템 설계

이 문서는 확대 MVP(로컬 독립 실행형 웹 UI + 실시간 WebSocket 스트리밍 + 내장 SQLite WAL + 동적 캡처 제어 + SQL/N+1 분석 + 락 상관관계 + JPA/OSIV Starter + Before-After 비교)를 구현하기 위한 시스템 구조, 프로세스 간 통신, 상태 전이, 동시성 및 핵심 알고리즘을 정의한다.

---

## 1. 시스템 토폴로지 및 컴포넌트 아키텍처

Scree는 부하 테스트 대상 JVM의 간섭을 최소화하기 위해 **수집(Target JVM)**과 **실시간 적재·저장·분석·브로드캐스트(`scree-server`)**, 그리고 **웹 대시보드(`scree-ui`)**를 물리적으로 분리한다.

> **절대 원칙**: Target JVM은 SQLite DB에 직접 쓰지 않으며, 브라우저 WebSocket도 직접 관리하지 않는다. 측정 대상 MySQL/PostgreSQL 역시 프로파일러 저장소로 절대 사용하지 않는다.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="../../assets/architecture/scree-architecture-dark.png">
    <img src="../../assets/architecture/scree-architecture.png" width="100%" alt="Scree System Architecture">
  </picture>
</p>

```mermaid
flowchart LR
  subgraph TargetJVM["Target Spring Boot JVM (Local / Isolated)"]
    Starter["scree-spring-boot-starter (AutoConfig + DataSource/HTTP BPP)"]
    Filter["CaptureRequestFilter (Servlet Filter)"]
    TxL["CaptureTransactionListener (JDBC / JPA Tx)"]
    HttpInt["CaptureHttpClientInterceptor (RestTemplate / RestClient)"]
    IDS["InstrumentedDataSource & JdbcLease + CallSiteResolver"]
    Norm["SqlNormalizer (Fingerprint + Masking)"]
    Ctrl["CaptureController (AtomicReference Session)"]
    Poller["LockPoller SPI (MySQL perf_schema | PostgreSQL pg_locks)"]
    Buf["Bounded Event Queue & Batch Flush JSONL Writer"]
    CtrlAPI["Local Control Endpoint (127.0.0.1 only)"]

    Starter --> Filter
    Starter --> TxL
    Starter --> HttpInt
    Starter --> IDS
    Starter --> CtrlAPI
    Filter --> Ctrl
    TxL --> Ctrl
    HttpInt --> Ctrl
    IDS --> Norm
    IDS --> Ctrl
    CtrlAPI --> Ctrl
    Ctrl --> Poller
    Ctrl --> Buf
  end

  subgraph DB["Observed Databases (MySQL 8.4 | PostgreSQL)"]
    AppDB["Application Schema (Primary / Read Replica)"]
    PS["Lock Views (performance_schema | pg_locks + pg_blocking_pids)"]
  end

  subgraph FS["Local Filesystem (~/.scree)"]
    JSONL["captures/captureId/events.jsonl (Immutable Raw)"]
    SQLITE["scree.db + -wal / -shm (SQLite WAL)"]
  end

  subgraph LocalServer["scree-server (Local Process)"]
    Tail["JsonlTailIngester (Byte Offset Tail)"]
    Store["SqliteCaptureStore (CaptureStore Repo)"]
    Analyzer["scree-analyzer (Attribution / Lock / SQL / Compare)"]
    Tick["LiveTickAggregator (250~500ms Batch)"]
    WSHub["WebSocket Hub (/ws/captures/id/live)"]
    Proxy["Control Proxy"]
    REST["REST API & Static SPA"]

    Tail --> Store
    Tail --> Analyzer
    Analyzer --> Store
    Analyzer --> Tick
    Tick --> WSHub
    REST --> Store
    REST --> Analyzer
    REST --> Proxy
  end

  subgraph Browser["scree-ui (React + TS + Vite)"]
    SPA["Dashboard SPA (Live Mode + 6 Core Views)"]
  end

  IDS -->|"HikariCP / Connector/J"| AppDB
  Poller -->|"Read-only Polling"| PS
  Buf -->|"100~200ms Batch Flush"| JSONL
  JSONL -->|"Real-time Tail"| Tail
  Store -->|"Single Writer / Multi Reader"| SQLITE
  Proxy -->|"HTTP Start / Stop / Status"| CtrlAPI
  SPA <-->|"HTTP REST"| REST
  WSHub -->|"WebSocket LIVE_TICK"| SPA
```

### 프로세스 분리 원칙
- **Target JVM**은 이벤트 수집과 `events.jsonl` 비동기 배치 flush만 담당하며, DB 적재·분석·집계·웹 UI/WebSocket 서빙을 수행하지 않는다.
- **`scree-server`**는 별도 CLI 프로세스(`scree serve --captures-dir ... --db-path ... --target http://127.0.0.1:8080`)로 기동하며, 실시간 Tail Ingest, 내장 SQLite WAL 저장·인덱싱, WebSocket Live Tick 브로드캐스트, REST API, 정적 SPA 호스팅, 대상 앱 제어 프록시를 전담한다.
- **이중 보관 역할 분담**: `events.jsonl`은 **불변 원시 아티팩트**(재인덱싱·공유·Perfetto 내보내기 원본), `~/.scree/scree.db`(SQLite WAL)는 **고속 조회·시간창 줌·다회 이력 비교용 인덱스 저장소**다.

---

## 2. 핵심 시퀀스 설계

### 2.1 웹 UI 기반 단기 윈도우 캡처 · 실시간 스트리밍 · 분석 흐름

```mermaid
sequenceDiagram
  autonumber
  actor Dev as 개발자 (Browser / scree-ui)
  participant Srv as scree-server (Tail + SQLite + WS)
  participant App as Target App (/internal/scree)
  participant Poller as MySqlLockPoller
  participant FS as events.jsonl
  participant DB as SQLite WAL (scree.db)

  Dev->>Srv: POST /api/captures/start (label, durationSec, pollMs)
  Srv->>App: POST /internal/scree/captures/start
  App->>FS: captureId/events.jsonl 생성 + CAPTURE_START 기록
  App->>Poller: 별도 모니터링 연결로 락 폴링 시작
  App-->>Srv: 202 Accepted (captureId, state=CAPTURING)
  Srv-->>Dev: 캡처 시작 + WS 연결 (/ws/captures/id/live)
  Dev->>Srv: WebSocket Connect
  Srv-->>Dev: SNAPSHOT (현재 상태·설정·초기 KPI)

  loop CAPTURING 동안 실시간 스트리밍
    App->>FS: 100~200ms (또는 256건) 배치 flush
    Poller->>FS: LOCK_POLL_SAMPLE / LOCK_WAIT_OBSERVED 기록
    Srv->>FS: JsonlTailIngester 바이트 오프셋 기준 신규 라인 읽기
    Srv->>DB: 단일 Writer 배치 트랜잭션 INSERT (200ms / 500건)
    Srv-->>Dev: WS LIVE_TICK (250~500ms 집계 KPI + 신규 Lease/Lock 배치)
    Note over Dev: 라이브 풀 포화도 · 자동 스크롤 타임라인 · 락 알림 갱신
  end

  Dev->>Srv: POST /api/captures/stop (또는 타이머 만료)
  Srv->>App: POST /internal/scree/captures/stop
  App->>Poller: 락 폴링 중지 및 마지막 샘플 대기
  App->>FS: 큐 drain 완료 후 CAPTURE_END + meta.json 기록
  App-->>Srv: 200 OK (captureId, summary, completeness)
  Srv->>FS: 잔여 라인 끝까지 Tail 완료
  Srv->>DB: 최종 집계 · SQL/N+1 인덱스 확정 + completeness 갱신
  Srv-->>Dev: WS CAPTURE_COMPLETED
  Note over Dev: SQLite 기반 전체 탐색 · 줌 · Compare 모드 자동 전환
```

### 2.2 단일 HTTP 요청 내 계측 실행 흐름

```mermaid
sequenceDiagram
  autonumber
  participant Req as HTTP Thread (Servlet)
  participant Filter as CaptureRequestFilter
  participant TxL as CaptureTransactionListener
  participant IDS as InstrumentedDataSource
  participant Hikari as HikariCP / Connector/J
  participant Lease as JdbcLease Proxy
  participant Session as CaptureSession (Lock-free)

  Req->>Filter: HTTP Request 진입
  Filter->>Session: enterRequest(requestId), begin()
  Filter->>TxL: Controller → @Transactional 진입
  TxL->>Session: BEFORE_BEGIN (transactionId 생성)
  TxL->>IDS: DataSource.getConnection()
  IDS->>Session: beginAcquire()
  IDS->>Hikari: delegate.getConnection()
  Hikari-->>IDS: raw Connection
  IDS->>Hikari: unwrap(JdbcConnection).getId() (무왕복)
  IDS->>Session: record(LEASE_ACQUIRE, leaseId, mysqlConnectionId)
  IDS-->>TxL: JdbcLease Proxy 반환
  TxL->>Session: AFTER_BEGIN

  Req->>Lease: prepareStatement(sql) → SqlNormalizer
  Lease->>Session: record(JDBC_OTHER, prepareStatement)
  Req->>Lease: PreparedStatement.executeQuery()
  Lease->>Session: record(JDBC_EXECUTE, sqlFingerprint, sqlTemplate)

  Note over Req,Lease: 애플리케이션 연산 / 외부 I/O / OSIV 지연 → NON_JDBC_RESIDUAL 후보

  TxL->>Session: BEFORE_COMMIT
  TxL->>Lease: Connection.commit()
  Lease->>Session: record(JDBC_COMMIT)
  TxL->>Session: AFTER_COMMIT
  TxL->>Lease: Connection.close() (OSIV 시 View 종료 후 발생 가능)
  Lease->>Session: record(LEASE_RELEASE, leaseDelta=-1)
  Filter->>Session: record(HTTP_REQUEST, route, status) & leaveRequest()
```

---

## 3. 동적 캡처 생명주기 상태 머신

앱 재시작 없이 여러 번 캡처를 반복하기 위해 `CaptureController`가 단일 활성 세션의 상태를 관리한다.

```mermaid
stateDiagram-v2
  [*] --> IDLE
  IDLE --> STARTING : start(config)
  STARTING --> CAPTURING : file opened & CAPTURE_START written
  STARTING --> FAILED : IO error / invalid config
  CAPTURING --> DRAINING : stop() / duration timer elapsed
  CAPTURING --> DRAINING : writer fatal error (fail-fast seal)
  DRAINING --> COMPLETED : queue drained & CAPTURE_END written
  DRAINING --> FAILED : drain timeout / CAPTURE_END write error
  COMPLETED --> IDLE : reset / ready for next capture
  FAILED --> IDLE : reset (error preserved in history)
```

### 상태 전이 불변식
1. 동시 캡처 세션은 **최대 1개**만 허용한다(`CAPTURING`/`DRAINING` 중 `start()` 호출 시 `409 Conflict`).
2. `IDLE` 상태에서는 `CaptureController.current()`가 `null`을 반환하며, `InstrumentedDataSource`는 래핑 없이 즉시 `delegate.getConnection()`을 반환한다(평상시 오버헤드 ~0).
3. `CAPTURING` 중에 발급된 `JdbcLease`가 `DRAINING` 종료 시점까지 반납되지 않았다면, `CAPTURE_END`에 `openLeases > 0`으로 기록하고 `completeness = INCOMPLETE`로 표시한다. 반납 시점의 `close()` 위임 자체는 세션 종료 후에도 정상 동작한다.

### 측정 실패 격리
1. 측정 코드의 오류는 앱에 전달하지 않는다. 앱은 원래 드라이버·트랜잭션·외부 호출의 결과나 예외를 그대로 받고, 래핑에 실패하면 원본 커넥션·Statement를 받는다.
2. 이벤트를 잃으면 `observationFailures`를 올리고 캡처를 `INCOMPLETE`로 표시한다. SQL 정규화만 실패하면 `sqlAnalysisFailures`를 올리고 실행 시간은 기록한다.
3. 예외는 하나다. `scree.capture.path`로 정적 캡처를 켰는데 파일을 열 수 없으면 앱 시작이 실패한다. 사용자가 직접 켠 설정의 오류를 숨기지 않기 위해서다.

---

## 4. 실시간 스트리밍 & SQLite WAL 적재 설계

### 4.1 2단계 배칭 파이프라인
부하 테스트 중 초당 수천~수만 건의 JDBC 이벤트가 발생할 때, 단건 디스크 sync나 단건 WebSocket 전송은 즉시 병목이 된다. 이를 **2단계 배칭**으로 해결한다.

1. **1단계 (`Target JVM` → `events.jsonl`)**:
   - 단일 백그라운드 Writer 스레드가 유한 큐에서 이벤트를 꺼내 메모리 버퍼에 모으고, **100~200ms 경과 또는 256건 도달 시** `flush()`한다.
   - HTTP/JDBC 스레드는 절대 파일 I/O를 기다리지 않으며, 큐 포화 시 즉시 드롭 후 `dropped`를 증가시킨다.
2. **2단계 (`scree-server` → SQLite WAL + WebSocket)**:
   - `JsonlTailIngester`가 50~100ms 주기로 파일 크기 증가분을 읽어 **SQLite 배치 트랜잭션**(200ms 또는 500건)으로 커밋한다.
   - `LiveTickAggregator`가 동일한 스트림을 인메모리 링/델타 버퍼에 모아 **250~500ms 단위 `LIVE_TICK`**으로 WebSocket 허브에 전달한다.

### 4.2 `JsonlTailIngester` 안전성 규칙
- **바이트 오프셋 추적**: 마지막으로 성공 처리한 `byte_offset`을 `ingest_checkpoints` 테이블에 함께 커밋한다.
- **미완성 라인 버퍼링**: Target JVM이 줄을 쓰는 중간에 Tail이 읽으면 마지막 개행(`\n`) 이전까지만 파싱하고, 남은 꼬리 바이트는 다음 주기에 이어 붙여 깨진 JSON 오류를 방지한다.
- **멱등 재시작(Idempotency)**: `scree-server`가 캡처 도중 또는 종료 후 재시작되어 체크포인트보다 앞부터 다시 읽더라도, 모든 테이블이 `(capture_id, event_id)` 또는 `(capture_id, lease_id)` 복합 PK로 `INSERT OR IGNORE` / `UPSERT` 되어 중복 적재가 발생하지 않는다.
- **종료 드레인 확인**: `CAPTURE_END` 레코드를 읽은 뒤에도 파일이 더 이상 커지지 않는지 1회 추가 확인한 후 최종 상태를 확정한다.

### 4.3 SQLite WAL 동시성 설정
`scree-server` 기동 시 다음 PRAGMA를 적용한다.

```sql
PRAGMA journal_mode = WAL;          -- 쓰기와 다중 읽기의 병행 허용
PRAGMA synchronous = NORMAL;        -- WAL 모드에서 안전성과 배치 쓰기 성능 균형
PRAGMA busy_timeout = 5000;         -- 짧은 잠금 경합 시 즉시 실패 대신 최대 5초 대기
PRAGMA foreign_keys = ON;           -- 논리 참조 무결성 보장
PRAGMA cache_size = -64000;         -- 약 64MB 페이지 캐시
PRAGMA temp_store = MEMORY;         -- 정렬/집계 임시 테이블 메모리 처리
```

- **단일 Writer + 다중 Reader 분리**:
  - `writerConnection` 1개는 `JsonlTailIngester`/메타 갱신 전용 큐에서만 사용해 `SQLITE_BUSY` 경합을 원천 차단한다.
  - `readerPool`(읽기 전용 연결 2~4개)은 웹 UI REST API 조회(Overview, Timeline 시간창 줌, Lock, SQL Hotspots, Compare)를 Writer와 블로킹 없이 병행 처리한다.
- **Repository 추상화**: 모든 SQLite 접근을 `CaptureStore` 인터페이스 뒤로 격리해 추후 PostgreSQL/DuckDB 교체 시 `scree-analyzer`와 `scree-ui` 계약을 보존한다.

### 4.4 WebSocket 백프레셔 및 느린 클라이언트 보호
- 브라우저 탭이 백그라운드로 내려가거나 네트워크 소비가 느려지면, 해당 세션의 송신 큐가 가득 찼을 때 **Ingeter나 다른 클라이언트를 절대 막지 않는다.**
- 중간 `LIVE_TICK`은 병합(최신 KPI 덮어쓰기) 또는 드롭하고, `seq` 번호 갭을 감지한 클라이언트가 `SNAPSHOT` 재동기화를 요청하도록 설계한다.

---

## 5. 동시성 및 관측자 효과 최소화 설계

부하 테스트 중 프로파일러가 병목을 왜곡(Observer Effect)하지 않도록 다음 동시성 구조를 채택한다.

### 5.1 Hot Path Lock-Free 전환 (Slice 1 대비 개선)
- **문제**: Slice 1 초안의 `CaptureSession`은 모든 `begin()`/`record()` 호출마다 단일 `synchronized (gate)`를 2회 잡고 내부에서 `ArrayBlockingQueue.offer()`를 호출해 고동시성 환경에서 스레드 경합이 발생할 수 있다.
- **설계**:
  - 활성 세션 참조: `AtomicReference<CaptureSession>`
  - 상태 및 진행 중 호출 수(in-flight): 64비트 `AtomicLong state`에 `[bit 63: accepting flag | bits 0..62: active count]`를 패킹해 CAS로 `begin()`/`end()` 원자적 처리(전역 `synchronized` 제거).
  - 통계 카운터(`observed`, `dropped`, `openLeases`): `LongAdder` 또는 `AtomicLong` 사용.
  - 이벤트 모델: `Map<String, Object>` 대신 `scree-core`의 불변 Java `record` 계층(`ScreeEvent` sealed interface)을 사용해 힙 할당과 직렬화 비용을 절감.
  - 이벤트 큐: 단일 소비자(Writer 스레드 1개) + 다중 생산자(HTTP 스레드) 구조의 유한 큐(`capacity` 기본 16,384). 큐 포화 시 블로킹 없이 즉시 드롭 후 `dropped` 증가.

### 5.2 로컬 제어 API 보안 가드
- `scree.control.enabled=false`가 기본값이다.
- 활성화 시에도 `HttpServletRequest.getRemoteAddr()`가 루프백(`127.0.0.1`, `0:0:0:0:0:0:0:1`, `::1`)이 아니면 `403 Forbidden`을 반환한다.
- 추가 안전장치로 `spring.profiles.active`에 `prod`/`production`이 포함된 경우 경고 로그와 함께 자동 비활성화하는 가드(`scree.control.allow-in-prod=false` 기본)를 둔다.

---

## 6. JPA / Hibernate + OSIV, 멀티 DataSource & 외부 HTTP I/O (`scree-spring-boot-starter`)

`scree-spring-boot-starter`는 대상 앱의 도메인 코드 수정 없이 다음 컴포넌트를 자동 구성한다.

1. **단일/멀티 `DataSource` 자동 래핑 (`ScreeDataSourceBeanPostProcessor` + `ScreePoolRegistry`)**
   - Primary + Read Replica 등 여러 `HikariDataSource` 빈이 초기화 완료된 직후 각 풀 고유의 `poolName`을 등록하고 `InstrumentedDataSource`로 감싼다.
   - `LazyConnectionDataSourceProxy`가 존재하는 경우, 프록시 **아래**(실제 `HikariDataSource` 바로 위)에 위치하도록 타입 검사 후 래핑해 지연 획득 경계를 정확히 보존한다.
   - `DbSessionIdResolver`는 MySQL Connector/J(`JdbcConnection.getId()`)와 PostgreSQL(`PGConnection.getBackendPID()`, 선택적 리플렉션)을 무왕복 0-RTT로 조회한다.
   - `JdbcLease`는 점유 시간이 `50ms` 이상인 슬로우 Lease 반납 시에만 `CallSiteResolver`(`StackWalker`)로 첫 애플리케이션 프레임(`Class.method(File.java:line)`)을 추출해 빠른 Lease에 0ns 오버헤드를 유지한다.
2. **외부 HTTP I/O 자동 인터셉터 (`CaptureHttpClientInterceptor`)**
   - `RestTemplate`과 `RestClient.Builder` 빈에 자동 부착되며, `IDLE` 시 단일 volatile 체크로 즉시 통과한다.
   - `CAPTURING` 시 쿼리 문자열·헤더·바디를 제거한 `host` + `path`만 `EXTERNAL_IO` 이벤트로 기록한다.
3. **트랜잭션 리스너 & DB 락 폴러 자동 선택**
   - `AbstractPlatformTransactionManager`(`JdbcTransactionManager` + `JpaTransactionManager`)에 `CaptureTransactionListener`를 자동 등록한다.
   - `ScreeAutoConfiguration`은 JDBC URL(`jdbc:mysql:` / `jdbc:postgresql:`)을 자동 감지해 `MySqlLockPoller` 또는 `PostgresLockPoller`를 선택한다.
4. **OSIV(Open Session In View) 관측 보장**
   - Scree는 대상 앱의 `spring.jpa.open-in-view` 설정을 절대 변경하지 않는다.
   - OSIV가 켜져 있을 때 `@Transactional` 종료(`AFTER_COMMIT`) 이후에도 커넥션이 `close()`되지 않고 HTTP 응답 직전까지 점유되는 패턴은 `transactionId == null` 상태의 지연 로딩 `JDBC_EXECUTE`로 관측한다. 트랜잭션 종료 뒤 SQL이 있을 때만 `osivExtended`로 표시한다.
   - SQL 없이 5ms 이상 쥐고 있던 Lease는 `postTxIdleHold`로 따로 센다. OSIV를 꺼도 커넥션 상태 복원이나 후처리로 생길 수 있어 OSIV로 단정하지 않는다. 지연 로딩이 없었던 OSIV 요청도 이쪽으로 분류된다.

---

## 7. 핵심 분석 알고리즘 설계

### 7.1 배타적 시간 분해 (Temporal Attribution Engine)

완전한 Lease(`LEASE_ACQUIRE[SUCCESS]` ~ 최초 `LEASE_RELEASE[SUCCESS]`) 구간 `[L_start, L_end)`에 대해 다음 불변식을 보장한다.

$$\sum_{k} \text{duration}(S_k) = L_{\text{end}} - L_{\text{start}}$$

1. **구간 수집**: 해당 `leaseId`에 속하는 모든 자식 작업 이벤트(`JDBC_EXECUTE`, `JDBC_COMMIT`, `JDBC_ROLLBACK`, `JDBC_OTHER`, `LEASE_RELEASE`)와 동일 요청/스레드 컨텍스트에서 `[L_start, L_end)`와 겹치는 `EXTERNAL_IO` 이벤트를 `[L_start, L_end)` 범위로 클리핑한다. `EXTERNAL_IO`는 `EXTERNAL_IO_OBSERVED` 카테고리로 배타 귀속된다.
2. **구간 정규화 및 겹침 처리**:
   - 시작 시각 기준 정렬 후 스위프 라인(Sweep Line)으로 인접/겹침 구간을 검사한다.
   - 정상적인 동기 단일 스레드 JDBC 호출에서는 구간이 겹치지 않는다. 만약 래퍼 재진입이나 비정상 시계/이벤트 이상으로 겹침이 발견되면 중복 합산하지 않고 해당 겹침 구간을 `UNKNOWN`으로 분리하고 경고 플래그(`OVERLAPPING_EVENTS`)를 남긴다.
   - `LEASE_RELEASE` 자체(`close()` 호출 소요 시간)는 `JDBC_OTHER`(또는 세부 서브타입 `CLOSE`)로 귀속해 점유 종료 경계까지 빠짐없이 설명한다.
3. **빈 구간 귀속**:
   - 자식 JDBC 이벤트 사이의 빈 구간은 **캡처가 완전(`COMPLETE`)할 때 `NON_JDBC_RESIDUAL`**로 귀속한다.
   - 캡처에 드롭(`dropped > 0`) 또는 불완전 종료(`INCOMPLETE`)가 있어 누락 이벤트가 존재할 가능성이 있으면, 해당 빈 구간은 `NON_JDBC_RESIDUAL`로 단정하지 않고 **`UNKNOWN`**(또는 `RESIDUAL_UNVERIFIED` 근거 태그)으로 표기한다.
4. **불완전 Lease 처리**:
   - `LEASE_RELEASE`가 없는 열린 Lease는 `status = OPEN_AT_CAPTURE_END`, `endOffsetNanos = captureEndOffsetNanos`로 표시하고 완전성 계산에서 분리한다.

### 7.2 SQL 정규화(Fingerprint) 및 N+1 탐지

#### 정규화 규칙 (`scree-core: SqlNormalizer`)
1. SQL 주석(`-- ...`, `/* ... */`) 제거
2. 문자열 리터럴(`'...'`, 이스케이프 `''` 포함) → `?`
3. 숫자 리터럴(정수/실수/16진수, 단 테이블·컬럼 식별자 내부 숫자 `col1` 제외) → `?`
4. `IN (?, ?, ...)` 형태의 가변 바인딩 목록 → `IN (?)`로 축약
5. 연속 공백/줄바꿈을 단일 공백으로 정규화하고 대소문자 키워드 정리
6. `sqlFingerprint = sha256(normalizedTemplate).substring(0, 16)` (16자리 hex)
7. 보안 모드:
   - `NORMALIZED` (기본): `sqlFingerprint` + `sqlTemplate`(최대 16,384자) 저장. 파일 크기를 줄이기 위해 전체 문장은 Fingerprint마다 한 번만 쓰고 반복 실행에는 앞 512자만 쓴다. 전체 문장 이벤트가 드롭되면 다음 실행에 다시 싣는다.
   - 정규화에 실패해도 앱의 SQL은 그대로 실행하고, 해당 실행은 SQL 식별자 없이 기록한다
   - `HASH_ONLY`: `sqlFingerprint`만 저장 (`sqlTemplate` 생략)
   - `OFF`: SQL 식별자 수집 안 함

#### N+1 의심 탐지 휴리스틱 (`scree-analyzer`)
- 동일 `requestId`(여러 Lease 합산)와 동일 `leaseId`를 각각 세어, 그 안에서 같은 `sqlFingerprint`가 **임계 횟수 이상(기본 `>= 5회`)** 반복 실행된 경우 N+1 의심 후보로 플래그한다.
- 후보별로 `repeatCount`, `totalExecNanos`, `shareOfLeaseTime`, `affectedRoutes`, `sampleLeaseIds`를 집계해 우선순위를 정렬한다.

### 7.3 MySQL / PostgreSQL 락 관측, Root Blocker & 데드락 탐지

#### 폴링 쿼리 (별도 읽기 전용 모니터링 연결 · `LockPoller` SPI)
- **MySQL (`MySqlLockPoller`)**: 설정된 간격(기본 `50ms`, 허용 범위 `20ms ~ 500ms`)으로 `performance_schema.data_lock_waits` / `data_locks` / `threads`를 조회한다.
- **PostgreSQL (`PostgresLockPoller`)**: `pg_stat_activity`, `pg_blocking_pids(w.pid)`, `pg_locks`, `pg_class`, `pg_namespace`를 조회해 동일한 `LOCK_POLL_SAMPLE` / `LOCK_WAIT_OBSERVED` 스키마(`backend PID`를 세션 ID로 사용)로 기록한다.

```sql
SELECT
  w.REQUESTING_ENGINE_TRANSACTION_ID AS waiter_trx_id,
  w.BLOCKING_ENGINE_TRANSACTION_ID   AS blocker_trx_id,
  wt.PROCESSLIST_ID                  AS waiter_conn_id,
  bt.PROCESSLIST_ID                  AS blocker_conn_id,
  wt.THREAD_ID                       AS waiter_thread_id,
  bt.THREAD_ID                       AS blocker_thread_id,
  wl.OBJECT_SCHEMA                   AS lock_schema,
  wl.OBJECT_NAME                     AS lock_table,
  wl.INDEX_NAME                      AS lock_index,
  wl.LOCK_TYPE                       AS lock_type,
  wl.LOCK_MODE                       AS lock_mode,
  wl.LOCK_STATUS                     AS lock_status
FROM performance_schema.data_lock_waits w
JOIN performance_schema.data_locks wl ON w.REQUESTING_ENGINE_LOCK_ID = wl.ENGINE_LOCK_ID
JOIN performance_schema.threads wt    ON w.REQUESTING_THREAD_ID = wt.THREAD_ID
JOIN performance_schema.threads bt    ON w.BLOCKING_THREAD_ID = bt.THREAD_ID
```

- 매 폴링마다 행이 0건이어도 `LOCK_POLL_SAMPLE`(폴링 시작/종료 `offsetNanos`, 소요 시간, 행 수, 오류 여부)을 기록한다.
- 연속된 두 `LOCK_POLL_SAMPLE` 사이의 간격이 설정 폴링 주기 × 2 이상 벌어지면 분석기가 `POLL_GAP`(미관측 공백)으로 표시한다.

#### 물리 세션 ↔ Lease 매핑 규칙
폴링 시각 `t_poll` (JVM 단조 시계 기준 `[pollStart, pollEnd]`)에 관측된 `mysqlConnectionId`에 대해:
- `lease.mysqlConnectionId == connId`이고 `[lease.start, lease.end]`가 `[pollStart, pollEnd]`와 교차하는 Lease 집합 `M`을 찾는다.
  - `|M| == 1` → `mappingStatus = MATCHED` (해당 `leaseId` 연결)
  - `|M| > 1` (매우 짧은 Lease가 폴링 창 안에 여러 번 재사용됨) → `mappingStatus = AMBIGUOUS` (후보 `leaseId` 목록 보존)
  - `|M| == 0` (외부 세션 또는 Scree 계측 밖 연결) → `mappingStatus = UNMATCHED` (물리 `mysqlConnectionId`만 보존)
- **비차감 원칙**: 매핑된 락 대기 관측은 Lease/SQL에 독립 근거로 첨부하며, `JDBC_EXECUTE` 시간에서 추정 락 대기 시간을 빼지 않는다.
- **Root Blocker & 데드락 순환 탐지 (`LockCorrelationEngine.buildView`)**:
  - **Root Blocker**: 다른 세션을 대기하지 않으면서(`out-degree == 0`) 하나 이상의 Waiter를 차단하고 있는 최상위 Blocker 노드를 `rootBlockerNodeIds`로 산출한다.
  - **데드락 순환**: `Waiter → Blocker` 방향 그래프에서 정규화 DFS로 순환 경로를 탐지해 `deadlockCycles`에 반환한다.

### 7.4 Before-After 비교, Markdown 리포트 & CI 게이트

- **`CompareEngine`**: 전역 KPI Δ(P95 획득 대기·점유, 실패, 락, 총 Lease, N+1, OSIV), 배타적 원인 비중 Δ, 라우트별 Δ, SQL Fingerprint Δ(`IMPROVED`, `REGRESSED`, `REMOVED_IN_TARGET`, `NEW_IN_TARGET`, `UNCHANGED`)를 산출한다.
- **`MarkdownReportExporter`**: 단일 캡처 및 Before-After 비교 결과를 GitHub PR 코멘트용 Markdown 표로 생성한다.
- **`CiGateEvaluator`**: `scree check` CLI가 `maxP95AcquireWaitMs`, `maxP95LeaseDurationMs`, `maxFailedAcquires`, `maxNPlusOneLeases`, `maxNPlusOneRequests`, `maxOsivLeases`, `maxPostTxIdleHolds`, `maxLockWaits`, `requireComplete` 임계치를 평가해 위반 시 exit code `1`을 반환한다.

### 7.5 커넥션 사용 경고

저장된 요청·Lease·외부 호출로 조회할 때 계산한다. 예전 캡처도 재색인 없이 볼 수 있다.

| 유형 | 판정 | 사례 Lease |
| --- | --- | --- |
| `REPEATED_ACQUIRE` | 한 요청이 Lease를 5번 이상 획득 | 가장 많이 획득한 요청의 첫 Lease |
| `CONCURRENT_LEASES` | 한 요청이 **같은 풀**의 Lease를 2개 이상 동시에 점유. 앞 Lease가 끝난 시각에 다음이 시작하면 겹침이 아니다 | 최대 동시 점유에 도달시킨 Lease |
| `EXTERNAL_IO_IN_TX` | `transactionId`가 있는 `EXTERNAL_IO`. 여러 Lease에 귀속된 호출도 한 번만 센다 | 가장 오래 걸린 호출이 쥔 Lease |

- 외부 호출은 라우트와 호스트로 묶는다. 경로에는 주문 번호 같은 식별자가 섞일 수 있어 묶는 기준에서 뺀다.
- 서로 다른 풀을 동시에 쥐는 것은 세지 않는다. 읽기·쓰기 분리처럼 의도한 구성일 수 있고 풀 하나를 스스로 막지 않는다.
- 요청 식별자는 스레드에 묶여 있어 비동기 작업이 빌린 Lease는 요청에 연결되지 않는다.
- 경고는 확인할 후보를 알려 주며, 기본 CI 게이트를 실패시키지 않는다. 필요하면 `check`에 임계치를 지정한다.
