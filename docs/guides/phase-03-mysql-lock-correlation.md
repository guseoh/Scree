# Phase 3 해설 · MySQL Performance Schema 락 폴링과 Lease 상관관계 매핑

커넥션 풀이 포화됐을 때 *"SQL 실행이 400ms 걸렸다"*는 사실만으로는 반쪽짜리 진단입니다. 그 400ms가 인덱스 누락 때문인지, 아니면 **다른 트랜잭션이 같은 행(Hot Row)의 InnoDB 락을 쥐고 있어서 멈춰 서 있었던 것인지** 알아야 전혀 다른 해결책(인덱스 튜닝 vs 트랜잭션 축소/락 순서 조정)을 고를 수 있습니다.

Phase 3에서는 **별도 모니터링 연결(`MySqlLockPoller`)**로 MySQL 8.4 Performance Schema의 락 대기 그래프를 폴링하고, 이를 **물리 세션 ID(`PROCESSLIST_ID`) + 시간창 교차 검사(`LockCorrelationEngine`)**로 Scree의 논리 Lease에 연결합니다.

---

## 1. 이 단계에서 해결하려는 문제

JDBC API 경계에서 보면 "느린 쿼리"와 "락을 기다리는 쿼리"는 둘 다 똑같이 `PreparedStatement.executeUpdate()`가 수백 ms 동안 반환되지 않는 현상으로 나타납니다. 애플리케이션 JVM은 MySQL 내부에서 어느 세션이 어느 행을 막고 있는지 전혀 모릅니다.

| 원인 | JDBC 관측 결과 | 실제 원인 | 올바른 처방 |
| --- | --- | --- | --- |
| 풀 스캔 느린 쿼리 | `executeQuery()` 400ms | 디스크/CPU 연산 | 인덱스 추가, 쿼리 재작성 |
| InnoDB 레코드 락 대기 | `executeUpdate()` 400ms | 다른 세션의 `FOR UPDATE` 미커밋 | 트랜잭션 축소, 외부 호출 분리, 락 순서 조정 |

이 둘을 구분하려면 **MySQL 서버 쪽에서 "누가(`BLOCKING`) 누구를(`REQUESTING`) 어떤 테이블/인덱스/모드로 막고 있는지"를 가져와Scree의 Lease 시간축에 겹쳐야** 합니다.

---

## 2. 꼭 알아야 할 핵심 개념과 실제 코드

### 2.1 MySQL 8.4 Performance Schema 3테이블 조인과 `THREAD_ID` vs `PROCESSLIST_ID`

MySQL 8.4에서 InnoDB 락 대기 관계를 조회할 때 가장 자주 하는 실수가 `data_lock_waits.REQUESTING_THREAD_ID`를 곧바로 `CONNECTION_ID()`라고 착각하는 것입니다.

- `performance_schema.threads.THREAD_ID`: Performance Schema **내부 스레드 번호**입니다. Connector/J `getId()` 값과 **전혀 다릅니다.**
- `performance_schema.threads.PROCESSLIST_ID`: 바로 이것이 MySQL 클라이언트 연결 번호(`CONNECTION_ID()`, 즉 Scree의 `mysqlConnectionId`)입니다.

그래서 [MySqlLockPoller.java](../../capture/src/main/java/io/github/guseoh/scree/capture/MySqlLockPoller.java)는 다음 4개 테이블 조인으로 대기 락 메타정보와 양쪽의 `PROCESSLIST_ID`를 정확히 가져옵니다.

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

```mermaid
flowchart LR
  W["data_lock_waits"] -->|"REQUESTING_ENGINE_LOCK_ID"| WL["data_locks (table, index, type, mode)"]
  W -->|"REQUESTING_THREAD_ID"| WT["threads (waiter PROCESSLIST_ID)"]
  W -->|"BLOCKING_THREAD_ID"| BT["threads (blocker PROCESSLIST_ID)"]
  WT -->|"mysqlConnectionId 교차"| L1["Waiter Lease"]
  BT -->|"mysqlConnectionId 교차"| L2["Blocker Lease"]
```

내부 백그라운드 스레드는 `PROCESSLIST_ID`가 `NULL`이거나 `0`이므로 폴링 루프에서 건너뜁니다.

### 2.2 왜 애플리케이션 HikariCP 풀을 절대 공유하면 안 되는가?

Scree가 진단하는 상황이 바로 **애플리케이션 커넥션 풀이 포화되어 대기 큐가 폭발하는 순간**입니다. 만약 락 폴러가 애플리케이션의 HikariCP 풀에서 커넥션을 빌려 쓰면, **정작 락 경합을 봐야 하는 가장 중요한 순간에 폴러 자신도 풀 획득 타임아웃으로 죽어버립니다.**

그래서 `MySqlLockPoller`는 별도의 `MonitorConnectionFactory`를 통해 **독립 읽기 전용 모니터링 연결 1개**만 유지합니다. 또한 `SELECT` 권한이 없거나 네트워크가 끊겨 `SQLException`이 발생해도 예외를 밖으로 던지지 않고 `LOCK_POLL_SAMPLE(outcome="FAILURE", sqlState, vendorCode)`만 남긴 뒤 연결을 닫고 다음 주기에 재연결합니다.

```java
long end = capture.now();
long duration = end - start;
String outcome = failure == null ? "SUCCESS" : "FAILURE";
capture.recordBackgroundEvent(new LockPollSampleEvent(
        ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(),
        "LOCK_POLL_SAMPLE", start, end, duration,
        pollId, rows.size(), outcome, CaptureSession.safeError(failure)
));
```

이때 `CaptureSession.recordBackgroundEvent()`는 Phase 1의 64비트 `ACCEPTING_BIT` + `publishing` 보호막을 그대로 쓰되 **`active`(HTTP/JDBC 진행 중 카운터)는 올리지 않습니다.** 그리고 `CaptureController.stop()`에서는 반드시 **`poller.close()` → `session.close()`** 순서로 닫아 마지막 샘플까지 유실 없이 드레인되고 `inFlight == 0` → `COMPLETE`로 끝나게 했습니다.

### 2.3 `MATCHED` / `AMBIGUOUS` / `UNMATCHED` 매핑 규칙과 `POLL_GAP`

폴링은 이산적인 순간 관측이므로 두 가지 불확실성을 정직하게 구분합니다.

| 매핑 상태 | 폴링 창 `[pollStart, pollEnd]`와 겹치는 동일 `mysqlConnectionId` Lease 수 | 그래프 노드 `kind` | 의미 |
| --- | --- | --- | --- |
| **`MATCHED`** | 정확히 **1개** | `LEASE` | 특정 Lease로 확실히 귀속 |
| **`AMBIGUOUS`** | **2개 이상** | `AMBIGUOUS_SESSION` | 짧은 Lease가 폴링 창 안에 여러 번 재사용됨 (임의 선택 금지!) |
| **`UNMATCHED`** | **0개** | `EXTERNAL_SESSION` | 계측 밖 배치/운영자 콘솔/다른 앱 세션 |

또한 연속된 두 `LOCK_POLL_SAMPLE` 사이 간격이 설정 주기의 **2배 이상(`>= 2 * intervalMs`)** 벌어지면, 그 구간에 `pollGapBefore = true`를 세우고 UI에 `POLL_GAP` 미관측 공백 밴드로 표시합니다.

실제 매핑 코드([LockCorrelationEngine.java](../../analyzer/src/main/java/io/github/guseoh/scree/analyzer/LockCorrelationEngine.java))입니다.

```java
private static MatchResult matchLease(Map<Long, List<ConnectionLeaseRecord>> leasesBySession,
                                      long connId, long pollStart, long pollEnd) {
    List<ConnectionLeaseRecord> candidates = leasesBySession.get(connId);
    if (candidates == null || candidates.isEmpty()) {
        return new MatchResult(null, "UNMATCHED");
    }
    List<ConnectionLeaseRecord> overlapping = new ArrayList<>();
    for (ConnectionLeaseRecord l : candidates) {
        if (l.startOffsetNanos() <= pollEnd && l.endOffsetNanos() >= pollStart) {
            overlapping.add(l);
        }
    }
    if (overlapping.size() == 1) {
        return new MatchResult(overlapping.getFirst().leaseId(), "MATCHED");
    }
    if (overlapping.size() > 1) {
        return new MatchResult(null, "AMBIGUOUS");
    }
    return new MatchResult(null, "UNMATCHED");
}
```

### 2.4 비차감 원칙: 왜 `JDBC_EXECUTE`에서 락 시간을 빼지 않는가?

50ms 간격 폴링에서 어떤 락 대기가 6번 관측됐다면 대략 `300ms`쯤 기다렸을 **가능성**이 높습니다. 그렇다고 `JDBC_EXECUTE = 420ms`를 *"SQL 실행 120ms + 락 대기 300ms"*로 쪼개버리면 거짓 숫자가 됩니다.
- 첫 폴링 직전(0~49ms)과 마지막 폴링 직후(0~49ms)에 얼마나 더 기다렸는지 알 수 없고,
- 락 획득 뒤 실제 실행에 얼마가 쓰였는지도 폴링만으로는 측정할 수 없습니다.

그래서 Scree는 **배타적 시간 분해(`lease_time_slices`)의 `JDBC_EXECUTE`는 관측된 그대로 100% 보존**하고, 락 대기 관계는 **`lock_wait_edges` 독립 근거**로 나란히 첨부합니다.

---

## 3. 설계 선택과 트레이드오프

| 결정 항목 | 선택 | 대안 | 이유 |
| --- | --- | --- | --- |
| 폴링 주기 | 기본 `50ms`, **`20~500ms` 클램핑** | `1ms` 초고빈도 / `1s` 저빈도 | `1ms`는 MySQL Performance Schema CPU 부하를 키우고, `1s`는 100~300ms 부하 테스트 락을 놓친다. |
| 빈 폴링 기록 | 0행이어도 `LOCK_POLL_SAMPLE` 기록 | 락 있을 때만 기록 | 락이 **없었던 것**과 폴러가 **멈췄거나 실패한 것(`POLL_GAP`)**을 구분하려면 빈 샘플이 필수다. |
| 스트리밍 vs 확정 매핑 | Ingest 중 `UNMATCHED` 임시 적재 → `finalizeCapture()` 시 정확 매핑 확정 | Ingest 시점에 즉시 매핑 | 비동기 도착 순서상 락 샘플이 `LEASE_ACQUIRE`보다 먼저 DB에 들어올 수 있기 때문이다. |
| 그래프 집계 | `LockCorrelationEngine.buildView()`로 `(waiter, blocker, table, index, type, mode)` 묶음 집계 | 원시 행 그대로 UI 전송 | 50ms 폴링에서 2초간 락이 걸리면 40개의 중복 화살표가 그려지므로 `observedSamples=40`인 1개 엣지로 압축한다. |

---

## 4. 실제 구현 구조와 검증 시퀀스

### 추가/변경된 핵심 파일

| 모듈 | 파일 | 역할 |
| --- | --- | --- |
| `capture` | `MySqlLockPoller.java` | 별도 읽기 전용 모니터링 연결, 20~500ms 클램핑, 실패 격리/재연결, `LOCK_POLL_SAMPLE`/`LOCK_WAIT_OBSERVED` 발행 |
| `capture` | `CaptureSession.java`, `CaptureController.java` | `recordBackgroundEvent()`, `stop()` 시 `poller.close()` → `session.close()` 순서 보장 |
| `analyzer` | `LockCorrelationEngine.java`, `CaptureAnalyzer.java` | `POLL_GAP`, `MATCHED`/`AMBIGUOUS`/`UNMATCHED`, `LockContentionView` 그래프 집계 |
| `server` | `CaptureStore.java`, `SqliteCaptureStore.java` | `findLocks(captureId)` 추가, 스트리밍 락 엣지 멱등 적재 |
| `testbed` | `TestbedMysqlTest.java` | 실제 MySQL 8.4.9 InnoDB 락 경합 3개 시나리오 통합 테스트 |

### 실제 MySQL 8.4.9 락 경합 재현 시퀀스 (`TestbedMysqlTest`)

```mermaid
sequenceDiagram
  autonumber
  participant B as "Thread 1 (Blocker Lease)"
  participant W as "Thread 2 (Waiter Lease)"
  participant P as "MySqlLockPoller (root, 30ms)"
  participant DB as "MySQL 8.4.9 InnoDB"

  B->>DB: SELECT ... WHERE id = 9001 FOR UPDATE
  Note over B,DB: X 레코드 락 획득
  B->>W: blockerLocked.countDown()
  W->>B: waiterReady.countDown()
  W->>DB: UPDATE entries SET ... WHERE id = 9001
  Note over W,DB: InnoDB 레코드 락 대기 시작 (450ms)
  P->>DB: performance_schema.data_lock_waits JOIN
  DB-->>P: waiterConnId, blockerConnId, table=entries, type=RECORD
  B->>DB: commit() (락 해제)
  DB-->>W: UPDATE 성공 -> commit()
```

---

## 5. 검증 결과 및 시행착오·개선 기록

- **테스트 데이터 격리**: 기존 `httpReadCommitRollbackAndDirectReadCorrelateWithNormalizedSql` 테스트가 `entries` 테이블 `id = 1`의 초기값(`'seed'`)을 검증하고 있으므로, 락 경합 테스트는 전용 행(`id = 9001`, `id = 9002`)을 `CREATE TABLE IF NOT EXISTS` + `INSERT IGNORE`로 준비해 JUnit 실행 순서에 관계없이 100% 독립적으로 동작하도록 설계했습니다.
- **권한/연결 오류 격리 검증**: `MonitorConnectionFactory`가 항상 `SQLException("SELECT command denied to user", "42000", 1142)`를 던져도 `LOCK_POLL_SAMPLE`에는 `sqlState="42000"`, `vendorCode=1142`만 기록되고 원시 메시지(`denied to user`)는 제외되며, 같은 캡처 안에서 애플리케이션 `SELECT 1`은 정상 `SUCCESS`함을 확인했습니다.
- **외부 세션 경계 검증**: 계측 밖 `DriverManager` 연결이 `id = 9002`를 잠그면 `waiterMappingStatus == "MATCHED"`, `blockerMappingStatus == "UNMATCHED"`, 노드 `kind == "EXTERNAL_SESSION"`으로 정확히 구분됩니다.
- **상세 증거**: [results/phase-03.md](../../results/phase-03.md)

---

## 6. 기술 블로그 추천 주제 & 글 구성 초안

### 주제 1. *"MySQL 8.4 `data_lock_waits`로 Blocker ↔ Waiter 그래프 복원하기 — `THREAD_ID`와 `PROCESSLIST_ID`의 함정"*
- **핵심 메시지**: Performance Schema 락 테이블은 애플리케이션 요청 ID는 물론 `CONNECTION_ID()`조차 직접 갖고 있지 않다. 3테이블 조인과 시간창 교차 매핑으로 논리 커넥션까지 역추적하는 방법을 다룬다.
- **블로그에 바로 넣을 자료**: 2.1절 SQL 조인 쿼리 + Mermaid 조인 다이어그램 + 실제 MySQL 8.4.9 InnoDB 락 테스트 시퀀스.
- **권장 목차**:
  1. "느린 쿼리"와 "락 대기 쿼리"가 앱에서는 똑같이 보이는 이유
  2. `THREAD_ID`를 `CONNECTION_ID()`로 착각하면 아무것도 매칭되지 않는다
  3. `data_lock_waits` + `data_locks` + `threads` 조인 해부
  4. 외부 세션(`UNMATCHED`)과 짧은 재사용(`AMBIGUOUS`)을 숨기지 않기

### 주제 2. *"풀 포화 순간에 죽지 않는 DB 락 모니터 만들기 — 별도 연결, 폴링 주기, 그리고 비차감 원칙"*
- **핵심 메시지**: 모니터링이 측정 대상 풀을 공유하거나 실패 예외를 전파하면 최악의 순간에 침묵하거나 장애를 키운다. 독립 연결, 실패 격리, `POLL_GAP`, 비차감 원칙을 실제 코드로 설명한다.
- **블로그에 바로 넣을 자료**: 2.2절 `MySqlLockPoller` + 2.3절 `matchLease()` 코드 + 3절 트레이드오프 비교표.
- **권장 목차**:
  1. HikariCP 풀을 공유하는 락 모니터가 포화 시 죽는 이유
  2. 0행 폴링도 반드시 `LOCK_POLL_SAMPLE`로 남겨야 하는 이유 (`POLL_GAP`)
  3. `poller.close()` → `session.close()` 종료 순서와 Lock-Free `recordBackgroundEvent()`
  4. 왜 50ms 폴링 추정치를 SQL 실행 시간에서 빼면 안 되는가?
