# Scree ERD 및 데이터 모델

Scree는 **원시 불변 아티팩트(`events.jsonl`)**와 **`scree-server` 단독 소유 내장 SQLite WAL(`~/.scree/scree.db`)**의 이중 역할을 사용한다. `JsonlTailIngester`가 `events.jsonl`을 실시간으로 읽어 SQLite에 배치 적재하며, 웹 UI REST API는 인덱스된 SQLite 테이블을 고속 조회한다.

---

## 1. 논리 ERD (Analyzed Domain Model)

```mermaid
erDiagram
  CAPTURE_RUN ||--o{ HTTP_REQUEST : contains
  CAPTURE_RUN ||--o{ TRANSACTION : contains
  CAPTURE_RUN ||--o{ ACQUIRE_ATTEMPT : contains
  CAPTURE_RUN ||--o{ PHYSICAL_SESSION : observes
  CAPTURE_RUN ||--o{ LOCK_POLL_SAMPLE : records
  CAPTURE_RUN ||--o{ SQL_FINGERPRINT : indexes
  CAPTURE_RUN ||--|| INGEST_CHECKPOINT : tracks

  HTTP_REQUEST ||--o{ TRANSACTION : scopes
  HTTP_REQUEST ||--o{ ACQUIRE_ATTEMPT : initiates
  TRANSACTION ||--o{ ACQUIRE_ATTEMPT : initiates

  ACQUIRE_ATTEMPT |o--o| CONNECTION_LEASE : grants
  PHYSICAL_SESSION ||--o{ CONNECTION_LEASE : hosts

  CONNECTION_LEASE ||--o{ JDBC_OPERATION : executes
  CONNECTION_LEASE ||--o{ LEASE_TIME_SLICE : decomposes_into
  SQL_FINGERPRINT ||--o{ JDBC_OPERATION : classifies

  LOCK_POLL_SAMPLE ||--o{ LOCK_WAIT_EDGE : observes
  PHYSICAL_SESSION ||--o{ LOCK_WAIT_EDGE : waiter_session
  PHYSICAL_SESSION ||--o{ LOCK_WAIT_EDGE : blocker_session
  CONNECTION_LEASE |o--o{ LOCK_WAIT_EDGE : mapped_waiter_lease
  CONNECTION_LEASE |o--o{ LOCK_WAIT_EDGE : mapped_blocker_lease

  CAPTURE_RUN {
    string captureId PK
    string label
    int schemaVersion
    string utcAnchor
    long durationNanos
    string status "CAPTURING | COMPLETED | FAILED"
    string completeness "COMPLETE | INCOMPLETE"
    long observedEvents
    long writtenEvents
    long droppedEvents
    long openLeases
    string sqlFingerprintMode "NORMALIZED | HASH_ONLY | OFF"
    string poolName
    int maxPoolSize
    string mysqlServerVersion
  }

  INGEST_CHECKPOINT {
    string captureId PK,FK
    long byteOffset
    long lastEventId
    string updatedAt
  }

  HTTP_REQUEST {
    string captureId PK,FK
    long requestId PK
    string httpMethod
    string routeTemplate
    int httpStatus
    string outcome "SUCCESS | FAILURE"
    long jvmThreadId
    long startOffsetNanos
    long endOffsetNanos
    long durationNanos
  }

  TRANSACTION {
    string captureId PK,FK
    long transactionId PK
    long requestId FK "nullable"
    string managerType "JDBC | JPA"
    string outcome "COMMITTED | ROLLED_BACK | BEGIN_FAILED | OPEN"
    boolean ambiguous
    long startOffsetNanos
    long endOffsetNanos
    long durationNanos
  }

  PHYSICAL_SESSION {
    string captureId PK,FK
    long mysqlConnectionId PK "MySQL PROCESSLIST_ID 또는 PostgreSQL backend PID"
    int slotIndex "UI 타임라인 정렬용 슬롯 번호"
    int leaseCount
    long totalLeaseNanos
  }

  ACQUIRE_ATTEMPT {
    string captureId PK,FK
    long acquireAttemptId PK
    long requestId FK "nullable"
    long transactionId FK "nullable"
    long leaseId FK "nullable (실패 시 null)"
    string poolName
    string outcome "SUCCESS | FAILURE"
    string errorClass "nullable"
    string sqlState "nullable"
    long startOffsetNanos
    long endOffsetNanos
    long waitDurationNanos
  }

  CONNECTION_LEASE {
    string captureId PK,FK
    long leaseId PK
    long acquireAttemptId FK
    long mysqlConnectionId FK "nullable (UNAVAILABLE)"
    string mysqlSessionStatus "AVAILABLE | UNAVAILABLE"
    long acquiredRequestId FK "nullable"
    long acquiredTransactionId FK "nullable"
    string routeTemplate "nullable"
    string leaseStatus "CLOSED | OPEN_AT_CAPTURE_END | CLOSE_FAILED"
    boolean hasOverlappingEvents
    boolean osivExtended "트랜잭션 종료 뒤 SQL 실행"
    boolean postTxIdleHold "트랜잭션 종료 뒤 SQL 없이 5ms 이상 점유"
    boolean hasLockWait
    long startOffsetNanos
    long endOffsetNanos
    long durationNanos
    string callSite "nullable (50ms 이상 슬로우 Lease StackWalker)"
  }

  SQL_FINGERPRINT {
    string captureId PK,FK
    string sqlFingerprint PK "16-char SHA-256 prefix"
    string sqlTemplate "nullable (HASH_ONLY 모드)"
    string sqlKind "SELECT | INSERT | UPDATE | DELETE | DDL | OTHER"
    long executionCount
    long totalDurationNanos
    long p95DurationNanos
    int nPlusOneSuspicionCount
  }

  JDBC_OPERATION {
    string captureId PK,FK
    long eventId PK
    long leaseId FK
    long requestId FK "nullable (호출 시점 관측)"
    long transactionId FK "nullable (호출 시점 관측)"
    string sqlFingerprint FK "nullable"
    string sqlTemplate "nullable (EXTERNAL_IO 시 대상 host/path 저장)"
    string sqlKind "nullable"
    string category "JDBC_EXECUTE | JDBC_COMMIT | JDBC_ROLLBACK | JDBC_OTHER | EXTERNAL_IO | LEASE_RELEASE"
    string jdbcMethod
    string rollbackScope "TRANSACTION | SAVEPOINT | null"
    string outcome "SUCCESS | FAILURE"
    string errorClass "nullable"
    long startOffsetNanos
    long endOffsetNanos
    long durationNanos
  }

  LEASE_TIME_SLICE {
    string captureId PK,FK
    long leaseId PK,FK
    int sliceOrder PK
    string attribution "JDBC_EXECUTE | JDBC_COMMIT_ROLLBACK | JDBC_OTHER | EXTERNAL_IO_OBSERVED | NON_JDBC_RESIDUAL | UNKNOWN"
    long sourceEventId "nullable (잔여/미상 구간은 null)"
    long startOffsetNanos
    long endOffsetNanos
    long durationNanos
  }

  LOCK_POLL_SAMPLE {
    string captureId PK,FK
    long pollId PK
    long startOffsetNanos
    long endOffsetNanos
    long durationNanos
    int waitRowCount
    boolean pollGapBefore
    string outcome "SUCCESS | FAILURE"
  }

  LOCK_WAIT_EDGE {
    string captureId PK,FK
    long edgeId PK
    long pollId FK
    long waiterConnId FK
    long blockerConnId FK
    long waiterLeaseId FK "nullable"
    long blockerLeaseId FK "nullable"
    string waiterMappingStatus "MATCHED | AMBIGUOUS | UNMATCHED"
    string blockerMappingStatus "MATCHED | AMBIGUOUS | UNMATCHED"
    string lockSchema
    string lockTable
    string lockIndex "nullable"
    string lockType "RECORD | TABLE"
    string lockMode
  }
```

### 핵심 관계 설명
1. **1 Physical Session : N Connection Leases**: 커넥션 풀에서 물리 커넥션은 재사용되므로, 하나의 `PHYSICAL_SESSION(mysqlConnectionId)`은 시간축 위에서 서로 겹치지 않는 여러 `CONNECTION_LEASE`를 호스팅한다.
2. **Acquire Attempt ↔ Connection Lease (1 : 0..1)**: 커넥션 획득 타임아웃 등 실패 시에는 `ACQUIRE_ATTEMPT`만 존재하고 `CONNECTION_LEASE`는 생성되지 않는다.
3. **소유권 vs 호출 컨텍스트**: `CONNECTION_LEASE`는 획득 시점의 `acquiredRequestId`/`acquiredTransactionId`를 보존하고, 개별 `JDBC_OPERATION`은 실제 실행 시점의 컨텍스트(`requestId`/`transactionId`)를 별도로 기록한다. 이 차이로 OSIV(트랜잭션 종료 후 커넥션 유지 및 추가 쿼리)나 컨텍스트 누수를 식별한다.
4. **Lease ↔ Lock Wait Edge (독립 근거 매핑)**: 락 대기는 DB 물리 세션(`waiterConnId`, `blockerConnId` — MySQL `PROCESSLIST_ID` 또는 PostgreSQL `backend PID`) 기준으로 관측되며, 분석기가 시간 구간 교차 검사로 `waiterLeaseId`/`blockerLeaseId`를 연결한다. 매핑 실패·중복은 `UNMATCHED`/`AMBIGUOUS`로 명시하며, 방향 그래프 분석으로 **Root Blocker**와 **데드락 순환(Deadlock Cycle)**을 산출한다.
5. **멀티 DataSource (Primary / Read Replica)**: `ACQUIRE_ATTEMPT.poolName`에 개별 풀 이름(예: `pool-primary`, `pool-replica`)이 보존되므로 타임라인 조회 시 `JOIN acquire_attempts`로 풀별 필터링과 가용 풀 목록(`availablePools`)을 즉시 제공한다.
6. **Capture Run ↔ Ingest Checkpoint (1 : 1)**: 실시간 Tail 재개 및 서버 재시작 시 중복 적재 없는 멱등 복구를 보장한다.

---

## 2. 로컬 저장 레이아웃 (원시 파일 + SQLite WAL 이중 역할)

기본 경로는 `~/.scree/` (환경변수 `SCREE_HOME` 또는 CLI 플래그로 변경 가능)다.

```text
~/.scree/
  ├── scree.db                 # scree-server 단독 소유 내장 SQLite (고속 조회·줌·비교 인덱스)
  ├── scree.db-wal             # WAL 쓰기 선행 로그 (단일 Writer ↔ 다중 Reader 동시성)
  ├── scree.db-shm             # WAL 공유 메모리 인덱스
  └── captures/
       ├── 20261224-133000-a1b2c3d4/
       │    ├── events.jsonl   # 불변 원시 아티팩트 (Source of Truth · 재인덱싱/공유 원본)
       │    └── meta.json      # 라벨, 태그, 완전성 요약 (Target 앱 종료 시 기록)
       └── 20261224-134210-e5f6g7h8/
            ├── events.jsonl
            └── meta.json
```

### 역할 분담 원칙
- **`events.jsonl` (불변 원본)**: Target JVM만 append하며, `scree.db`가 손상되거나 스키마가 업그레이드되면 언제든 재적재(rebuild)할 수 있다. 다른 개발자에게 공유하거나 Perfetto JSON으로 변환할 때도 이 파일을 사용한다.
- **`scree.db` (SQLite WAL 인덱스)**: `scree-server`만 접근한다. 캡처가 많아지고 이벤트가 수십만 건 쌓여도 시간창 줌, 라우트 필터, SQL 집계, Before-After 비교를 밀리초 단위로 처리한다.

---

## 3. 물리 SQLite WAL 스키마 (`SqliteSchema.java`) 및 인덱스 설계

> 기존 사용자의 `~/.scree/scree.db` 하위 호환을 위해 `SqliteSchema.ensureColumnExists(...)`가 기동 시 `PRAGMA table_info(...)`를 확인하고 신규 컬럼(`connection_leases.call_site` 등)을 멱등하게 `ALTER TABLE ADD COLUMN`으로 마이그레이션한다.

```sql
-- 1. 캡처 실행 메타
CREATE TABLE IF NOT EXISTS capture_runs (
  capture_id            TEXT PRIMARY KEY,
  label                 TEXT NOT NULL,
  tags_json             TEXT NOT NULL DEFAULT '[]',
  schema_version        INTEGER NOT NULL,
  utc_anchor            TEXT NOT NULL,
  duration_nanos        INTEGER NOT NULL DEFAULT 0,
  status                TEXT NOT NULL, -- CAPTURING | COMPLETED | FAILED
  completeness          TEXT NOT NULL, -- COMPLETE | INCOMPLETE
  observed_events       INTEGER NOT NULL DEFAULT 0,
  written_events        INTEGER NOT NULL DEFAULT 0,
  dropped_events        INTEGER NOT NULL DEFAULT 0,
  open_leases           INTEGER NOT NULL DEFAULT 0,
  writer_failed         INTEGER NOT NULL DEFAULT 0,
  drain_timed_out       INTEGER NOT NULL DEFAULT 0,
  observation_failures  INTEGER NOT NULL DEFAULT 0, -- 측정 오류로 잃은 이벤트 수
  sql_analysis_failures INTEGER NOT NULL DEFAULT 0, -- SQL 식별자 없이 기록한 실행 수
  sql_fingerprint_mode  TEXT NOT NULL,
  lock_poll_interval_ms INTEGER,
  pool_name             TEXT,
  max_pool_size         INTEGER,
  mysql_server_version  TEXT,
  events_path           TEXT NOT NULL,
  created_at            TEXT NOT NULL,
  updated_at            TEXT NOT NULL
);

-- 2. 실시간 Tail 체크포인트 (멱등 복구용)
CREATE TABLE IF NOT EXISTS ingest_checkpoints (
  capture_id    TEXT PRIMARY KEY REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
  byte_offset   INTEGER NOT NULL DEFAULT 0,
  last_event_id INTEGER NOT NULL DEFAULT 0,
  updated_at    TEXT NOT NULL
);

-- 3. HTTP 요청
CREATE TABLE IF NOT EXISTS http_requests (
  capture_id         TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
  request_id         INTEGER NOT NULL,
  http_method        TEXT NOT NULL,
  route_template     TEXT,
  http_status        INTEGER,
  outcome            TEXT NOT NULL,
  jvm_thread_id      INTEGER,
  start_offset_nanos INTEGER NOT NULL,
  end_offset_nanos   INTEGER NOT NULL,
  duration_nanos     INTEGER NOT NULL,
  error_class        TEXT,
  PRIMARY KEY (capture_id, request_id)
);

-- 4. Spring 트랜잭션
CREATE TABLE IF NOT EXISTS transactions (
  capture_id         TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
  transaction_id     INTEGER NOT NULL,
  request_id         INTEGER,
  manager_type       TEXT NOT NULL, -- JDBC | JPA
  outcome            TEXT NOT NULL, -- COMMITTED | ROLLED_BACK | BEGIN_FAILED | OPEN
  ambiguous          INTEGER NOT NULL DEFAULT 0,
  start_offset_nanos INTEGER NOT NULL,
  end_offset_nanos   INTEGER NOT NULL,
  duration_nanos     INTEGER NOT NULL,
  PRIMARY KEY (capture_id, transaction_id)
);

-- 5. MySQL 물리 세션 (타임라인 레인)
CREATE TABLE IF NOT EXISTS physical_sessions (
  capture_id          TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
  mysql_connection_id INTEGER NOT NULL,
  slot_index          INTEGER NOT NULL,
  lease_count         INTEGER NOT NULL DEFAULT 0,
  total_lease_nanos   INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (capture_id, mysql_connection_id)
);

-- 6. 커넥션 획득 시도
CREATE TABLE IF NOT EXISTS acquire_attempts (
  capture_id         TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
  acquire_attempt_id INTEGER NOT NULL,
  request_id         INTEGER,
  transaction_id     INTEGER,
  lease_id           INTEGER,
  pool_name          TEXT,
  outcome            TEXT NOT NULL, -- SUCCESS | FAILURE
  error_class        TEXT,
  sql_state          TEXT,
  vendor_code        INTEGER,
  start_offset_nanos INTEGER NOT NULL,
  end_offset_nanos   INTEGER NOT NULL,
  wait_duration_nanos INTEGER NOT NULL,
  PRIMARY KEY (capture_id, acquire_attempt_id)
);

-- 7. 커넥션 대여 (Lease)
CREATE TABLE IF NOT EXISTS connection_leases (
  capture_id              TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
  lease_id                INTEGER NOT NULL,
  acquire_attempt_id      INTEGER NOT NULL,
  mysql_connection_id     INTEGER,
  mysql_session_status    TEXT NOT NULL, -- AVAILABLE | UNAVAILABLE
  acquired_request_id     INTEGER,
  acquired_transaction_id INTEGER,
  route_template          TEXT,
  lease_status            TEXT NOT NULL, -- CLOSED | OPEN_AT_CAPTURE_END | CLOSE_FAILED
  has_overlapping_events  INTEGER NOT NULL DEFAULT 0,
  osiv_extended           INTEGER NOT NULL DEFAULT 0,
  has_lock_wait           INTEGER NOT NULL DEFAULT 0,
  start_offset_nanos      INTEGER NOT NULL,
  end_offset_nanos        INTEGER NOT NULL,
  duration_nanos          INTEGER NOT NULL,
  call_site               TEXT, -- 50ms 이상 슬로우 Lease의 StackWalker 호출 위치
  post_tx_idle_hold       INTEGER NOT NULL DEFAULT 0, -- 기존 DB에는 시작할 때 열을 추가
  PRIMARY KEY (capture_id, lease_id)
);

-- 8. 정규화 SQL Fingerprint 집계 테이블
CREATE TABLE IF NOT EXISTS sql_fingerprints (
  capture_id               TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
  sql_fingerprint          TEXT NOT NULL,
  sql_template             TEXT,
  sql_kind                 TEXT NOT NULL,
  execution_count          INTEGER NOT NULL DEFAULT 0,
  total_duration_nanos     INTEGER NOT NULL DEFAULT 0,
  p95_duration_nanos       INTEGER NOT NULL DEFAULT 0,
  max_per_lease_repeat     INTEGER NOT NULL DEFAULT 0,
  n_plus_one_suspicion_cnt INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (capture_id, sql_fingerprint)
);

-- 9. 개별 JDBC / 외부 HTTP I/O 작업
CREATE TABLE IF NOT EXISTS jdbc_operations (
  capture_id         TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
  event_id           INTEGER NOT NULL,
  lease_id           INTEGER NOT NULL,
  request_id         INTEGER,
  transaction_id     INTEGER,
  sql_fingerprint    TEXT,
  sql_template       TEXT,
  sql_kind           TEXT,
  category           TEXT NOT NULL, -- JDBC_EXECUTE | JDBC_COMMIT | JDBC_ROLLBACK | JDBC_OTHER | EXTERNAL_IO | LEASE_RELEASE
  jdbc_method        TEXT NOT NULL,
  rollback_scope     TEXT,
  outcome            TEXT NOT NULL,
  error_class        TEXT,
  sql_state          TEXT,
  vendor_code        INTEGER,
  start_offset_nanos INTEGER NOT NULL,
  end_offset_nanos   INTEGER NOT NULL,
  duration_nanos     INTEGER NOT NULL,
  -- 외부 호출 1건은 그동안 쥐고 있던 모든 Lease에 귀속된다. 예전 키의 DB는 서버 시작 시 행을 보존하며 변환한다.
  PRIMARY KEY (capture_id, event_id, lease_id)
);

-- 10. Lease 배타적 시간 분해 슬라이스
CREATE TABLE IF NOT EXISTS lease_time_slices (
  capture_id         TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
  lease_id           INTEGER NOT NULL,
  slice_order        INTEGER NOT NULL,
  attribution        TEXT NOT NULL, -- JDBC_EXECUTE | JDBC_COMMIT_ROLLBACK | JDBC_OTHER | EXTERNAL_IO_OBSERVED | NON_JDBC_RESIDUAL | UNKNOWN
  source_event_id    INTEGER,
  start_offset_nanos INTEGER NOT NULL,
  end_offset_nanos   INTEGER NOT NULL,
  duration_nanos     INTEGER NOT NULL,
  PRIMARY KEY (capture_id, lease_id, slice_order)
);

-- 11. MySQL 락 폴링 샘플
CREATE TABLE IF NOT EXISTS lock_poll_samples (
  capture_id         TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
  poll_id            INTEGER NOT NULL,
  start_offset_nanos INTEGER NOT NULL,
  end_offset_nanos   INTEGER NOT NULL,
  duration_nanos     INTEGER NOT NULL,
  wait_row_count     INTEGER NOT NULL DEFAULT 0,
  poll_gap_before    INTEGER NOT NULL DEFAULT 0,
  outcome            TEXT NOT NULL,
  PRIMARY KEY (capture_id, poll_id)
);

-- 12. MySQL 락 대기 관계 엣지
CREATE TABLE IF NOT EXISTS lock_wait_edges (
  capture_id             TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
  edge_id                INTEGER NOT NULL,
  poll_id                INTEGER NOT NULL,
  waiter_conn_id         INTEGER NOT NULL,
  blocker_conn_id        INTEGER NOT NULL,
  waiter_thread_id       INTEGER,
  blocker_thread_id      INTEGER,
  waiter_trx_id          TEXT,
  blocker_trx_id         TEXT,
  waiter_lease_id        INTEGER,
  blocker_lease_id       INTEGER,
  waiter_mapping_status  TEXT NOT NULL, -- MATCHED | AMBIGUOUS | UNMATCHED
  blocker_mapping_status TEXT NOT NULL, -- MATCHED | AMBIGUOUS | UNMATCHED
  lock_schema            TEXT,
  lock_table             TEXT,
  lock_index             TEXT,
  lock_type              TEXT,
  lock_mode              TEXT,
  lock_status            TEXT,
  PRIMARY KEY (capture_id, edge_id)
);
```

### 조회 패턴별 핵심 인덱스 설계

| 조회 패턴 (API/UI) | 인덱스 | 선정 이유 |
| --- | --- | --- |
| 타임라인 시간창 줌 (`/timeline?from&to`) | `idx_leases_time (capture_id, start_offset_nanos, end_offset_nanos)` | 수만 건 Lease 중 현재 보이는 시간창만 빠르게 범위 스캔 |
| 물리 세션/슬롯별 레인 정렬 | `idx_leases_session_time (capture_id, mysql_connection_id, start_offset_nanos)` | 레인별 Lease 시간순 렌더링 및 락 매핑 교차 검사 고속화 |
| 실패 획득 타임라인 마커 | `idx_acquire_outcome_time (capture_id, outcome, start_offset_nanos)` | 실패 획득(`FAILURE`) 건만 즉시 추출 |
| 단일 Lease 드릴다운 (`/leases/{leaseId}`) | `idx_jdbc_ops_lease_time (capture_id, lease_id, start_offset_nanos)` | Lease 내 전체 JDBC 호출을 시간순으로 조회 |
| SQL 핫스팟 및 N+1 탐색 (`/sql-hotspots`) | `idx_jdbc_ops_fingerprint (capture_id, sql_fingerprint)` | 특정 쿼리의 실행 목록·샘플 Lease 역추적 |
| 락 경합 그래프 및 Lease 연결 (`/locks`) | `idx_lock_edges_poll (capture_id, poll_id)`<br>`idx_lock_edges_waiter (capture_id, waiter_lease_id)`<br>`idx_lock_edges_blocker (capture_id, blocker_lease_id)` | 폴링 회차별 집계 및 Lease 기준 Blocker/Waiter 양방향 조회 |
| 라우트 필터링 | `idx_leases_route (capture_id, route_template, start_offset_nanos)` | 특정 API 엔드포인트만 필터링한 타임라인 |
| 타임라인 시간창 슬라이스 조회 | `idx_slices_capture_time (capture_id, start_offset_nanos, end_offset_nanos)` | 타임라인 줌 범위 내 `lease_time_slices` 고속 범위 스캔 |

---

## 4. JSONL 이벤트 스키마 v2 (`scree-core`)

모든 이벤트는 `scree-core`의 `sealed interface ScreeEvent` 구현 `record`로 정의되며, 한 줄에 하나의 JSON 객체로 직렬화된다.

### 공통 봉투(Envelope) 필드

| 필드 | 타입 | 필수 | 설명 |
| --- | --- | --- | --- |
| `schemaVersion` | `int` | Y | 스키마 버전 (`2`) |
| `captureId` | `string` | Y | 캡처 고유 ID |
| `eventId` | `long` | Y | 캡처 내 단조 증가 이벤트 ID (인과 순서 기준 아님) |
| `type` | `string` | Y | 이벤트 유형 discriminator |
| `startOffsetNanos` | `long` | Y | `CAPTURE_START`의 `System.nanoTime()` 대비 상대 시작 시각 |
| `endOffsetNanos` | `long` | Y | 상대 종료 시각 (순간 이벤트는 `start == end`) |
| `durationNanos` | `long` | Y | `endOffsetNanos - startOffsetNanos` |
| `jvmThreadId` | `long` | 조건부 | 이벤트 발생 JVM 스레드 ID |
| `requestId` | `long` | 선택 | 호출 시점 관측 HTTP 요청 ID |
| `transactionId` | `long` | 선택 | 호출 시점 관측 Spring 트랜잭션 ID |

### 이벤트 유형별 페이로드

| `type` | 주요 전용 필드 | 비고 |
| --- | --- | --- |
| `CAPTURE_START` | `label`, `tags[]`, `utcAnchor`, `javaVersion`, `screeVersion`, `poolName`, `maxPoolSize`, `sqlFingerprintMode`, `lockPollIntervalMs`, `bufferCapacity`, `drainTimeoutMillis` | 파일 첫 레코드 |
| `HTTP_REQUEST` | `httpMethod`, `route`, `httpStatus`, `outcome`, `error?` | 쿼리 문자열·요청 본문 제외 |
| `TX_BOUNDARY` | `transactionId`, `managerType`, `phase`(`BEFORE_BEGIN`..`AFTER_ROLLBACK`), `outcome?`, `error?` | 순간 이벤트 |
| `LEASE_ACQUIRE` | `poolName`, `acquireAttemptId`, `leaseId?`, `outcome`, `mysqlSessionStatus?`, `mysqlConnectionId?`, `error?` | 실패 시 `leaseId` 없음 |
| `JDBC_EXECUTE` | `poolName`, `leaseId`, `jdbcMethod`, `acquiredRequestId?`, `acquiredTransactionId?`, `sqlFingerprint?`, `sqlTemplate?`, `sqlKind?`, `outcome`, `error?` | **v2 추가**: SQL Fingerprint/Template. 템플릿은 Fingerprint별 첫 실행에만 최대 16,384자를 싣고 이후에는 앞 512자만 싣는다. 분석기는 가장 긴 값을 쓴다 |
| `JDBC_COMMIT` | `poolName`, `leaseId`, `jdbcMethod`, `acquiredRequestId?`, `acquiredTransactionId?`, `outcome`, `error?` | 명시적 commit |
| `JDBC_ROLLBACK` | `poolName`, `leaseId`, `jdbcMethod`, `rollbackScope`(`TRANSACTION`/`SAVEPOINT`), `acquiredRequestId?`, `acquiredTransactionId?`, `outcome`, `error?` | 명시적 rollback |
| `JDBC_OTHER` | `poolName`, `leaseId`, `jdbcMethod`, `acquiredRequestId?`, `acquiredTransactionId?`, `outcome`, `error?` | `prepareStatement`, `setAutoCommit` 등 |
| `LEASE_RELEASE` | `poolName`, `leaseId`, `jdbcMethod`(`close`), `acquiredRequestId?`, `acquiredTransactionId?`, `outcome`, `error?`, `callSite?` | 최초 성공 close만 반납 완료 · 50ms 이상 슬로우 Lease 시 `callSite` 기록 |
| `EXTERNAL_IO` | `ioType`(`HTTP`), `httpMethod`, `targetHost`, `targetPath`, `httpStatus?`, `outcome`, `error?` | `RestTemplate`/`RestClient` 외부 HTTP 호출 관측(쿼리·헤더·바디 제외) |
| `LOCK_POLL_SAMPLE` | `pollId`, `waitRowCount`, `outcome`, `error?` | **v2 추가**: MySQL/PostgreSQL 폴링 성공·소요·공백 근거 |
| `LOCK_WAIT_OBSERVED` | `pollId`, `waiterConnId`, `blockerConnId`, `waiterThreadId`, `blockerThreadId`, `waiterTrxId`, `blockerTrxId`, `lockSchema`, `lockTable`, `lockIndex?`, `lockType`, `lockMode`, `lockStatus` | **v2 추가**: MySQL Performance Schema 또는 PostgreSQL `pg_locks` 관측 행 |
| `CAPTURE_END` | `status`(`COMPLETE`/`INCOMPLETE`), `observed`, `written`, `dropped`, `unwritten`, `openLeases`, `inFlight`, `writerFailed`, `drainTimedOut`, `observationFailures`, `sqlAnalysisFailures`(예전 파일에 없으면 0) | 파일 마지막 레코드 |

### 안전한 오류 객체 (`error`)
원시 예외 메시지에는 민감 파라미터가 섞일 수 있으므로 다음 3개 필드만 허용한다.
```json
{
  "exceptionClass": "java.sql.SQLTransientConnectionException",
  "sqlState": "08001",
  "vendorCode": 1205
}
```

### 스키마 v1(Slice 1 초안) 대비 변경점
1. `CAPTURE_START`에 `label`, `tags`, `maxPoolSize`, `sqlFingerprintMode`, `lockPollIntervalMs` 추가.
2. `JDBC_EXECUTE`에 `sqlFingerprint`, `sqlTemplate`, `sqlKind` 추가(보안 모드에 따라 선택적 포함).
3. `TX_BOUNDARY`에 `managerType`(`JDBC` / `JPA`) 추가.
4. MySQL 락 관측용 `LOCK_POLL_SAMPLE`, `LOCK_WAIT_OBSERVED` 이벤트 2종 추가.
5. `scree-analyzer`는 `schemaVersion: 1` 캡처도 하위 호환으로 읽되 SQL/락 필드가 없음을 그대로 표시한다.
