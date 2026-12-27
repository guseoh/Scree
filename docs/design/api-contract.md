# Scree API 계약

이 문서는 세 개의 통신 경계를 정의한다.
1. **Target App Local Control API**: `scree-capture`가 대상 Spring Boot 앱 내부에서 루프백(`127.0.0.1`) 전용으로 노출하는 제어 API.
2. **Local Web Server REST API**: `scree-server`가 `scree-ui` 브라우저 SPA에 제공하는 분석·비교·제어 프록시 API (SQLite WAL 조회 기반).
3. **Real-Time WebSocket Streaming API**: 캡처 진행 중 `scree-server`가 `scree-ui`에 250~500ms 단위 라이브 집계·배치(`LIVE_TICK`)를 푸시하는 WebSocket 계약.

모든 시간 필드는 정밀도 손실을 막기 위해 나노초(`*Nanos`, 정수) 또는 밀리초(`*Ms`, 소수 2자리 허용)로 명시하며, 단위 접미사를 생략하지 않는다.

---

## 1. Target App Local Control API (`scree-capture`)

- **Base Path**: `/internal/scree` (설정 `scree.control.base-path`로 변경 가능)
- **보안 가드**: `scree.control.enabled=true`일 때만 등록되며, 루프백 이외의 원격 IP 요청은 `403 Forbidden` 반환.

### 1.1 상태 조회 · `GET /internal/scree/status`

```json
{
  "state": "CAPTURING",
  "appName": "pawcycle-backend",
  "poolName": "HikariPool-1",
  "maxPoolSize": 10,
  "activeConnections": 8,
  "pendingThreads": 12,
  "currentCapture": {
    "captureId": "20261224-133000-a1b2c3d4",
    "label": "checkout-before",
    "startedAtUtc": "2026-12-24T04:30:00.123Z",
    "elapsedMs": 12450,
    "durationLimitSec": 30,
    "observedEvents": 18420,
    "droppedEvents": 0,
    "openLeases": 8
  }
}
```

### 1.2 캡처 시작 · `POST /internal/scree/captures/start`

**Request**
```json
{
  "label": "checkout-before-fetch-join",
  "tags": ["checkout", "k6-50vu"],
  "durationSeconds": 30,
  "bufferCapacity": 16384,
  "sqlFingerprintMode": "NORMALIZED",
  "lockPolling": {
    "enabled": true,
    "intervalMs": 50
  }
}
```

**Response · `202 Accepted`**
```json
{
  "captureId": "20261224-133000-a1b2c3d4",
  "state": "CAPTURING",
  "eventsPath": "C:/Users/guseo/.scree/captures/20261224-133000-a1b2c3d4/events.jsonl"
}
```
- 이미 캡처 중이면 `409 Conflict` (`errorCode: "CAPTURE_ALREADY_RUNNING"`).

### 1.3 캡처 중지 · `POST /internal/scree/captures/stop`

**Response · `200 OK`**
```json
{
  "captureId": "20261224-133000-a1b2c3d4",
  "state": "COMPLETED",
  "completeness": "COMPLETE",
  "summary": {
    "observedEvents": 48210,
    "writtenEvents": 48210,
    "droppedEvents": 0,
    "unwrittenEvents": 0,
    "openLeases": 0,
    "writerFailed": false,
    "drainTimedOut": false
  }
}
```
- 활성 캡처가 없으면 `409 Conflict` (`errorCode: "NO_ACTIVE_CAPTURE"`).

---

## 2. Local Web Server REST API (`scree-server` → `scree-ui`)

- **Base URL**: `http://127.0.0.1:19420/api` (CLI `--port`로 변경 가능)

### 2.1 대상 앱 연결 및 캡처 제어 프록시

| Method & Path | 설명 |
| --- | --- |
| `GET /api/target/status` | 설정된 대상 앱 `/internal/scree/status` 조회 (`connected: true/false` 포함) |
| `PUT /api/target/config` | 대상 앱 Control URL 동적 변경 (`{ "controlBaseUrl": "http://127.0.0.1:8080/internal/scree" }`) |
| `POST /api/captures/start` | 대상 앱에 캡처 시작 위임 후 `JsonlTailIngester` 즉시 기동 |
| `POST /api/captures/stop` | 대상 앱에 캡처 중지 위임 후 잔여 Tail·SQLite 확정 완료 응답 |

### 2.2 캡처 목록 및 관리

| Method & Path | 설명 |
| --- | --- |
| `GET /api/captures` | SQLite `capture_runs` 기반 캡처 목록 조회 (최신순, `label`/`tag` 필터 지원) |
| `POST /api/demo/seed` | 1클릭 데모 시나리오(`demo-checkout-before`, `demo-checkout-after`) SQLite WAL 즉시 적재 |
| `POST /api/captures/import` | 원시 `events.jsonl` 업로드 가져오기(최대 32MB, 선택 쿼리 `?label=...`, `201 Created`, ID 충돌 시 자동 접미사 부여) |
| `PATCH /api/captures/{captureId}` | 캡처 `label` 또는 `tags` 수정 (SQLite + `meta.json` 갱신) |
| `DELETE /api/captures/{captureId}` | SQLite 레코드(`ON DELETE CASCADE`) 및 로컬 캡처 디렉터리 삭제 |
| `POST /api/captures/{captureId}/reindex` | `events.jsonl` 원본에서 SQLite 인덱스 재구축 |
| `GET /api/captures/{captureId}/export/perfetto` | 보조 기능: Perfetto Trace Event Format JSON 다운로드 |
| `GET /api/captures/{captureId}/export/markdown` | 단일 캡처 GitHub-Flavored Markdown 분석 리포트(`.md`) 다운로드 |
| `GET /api/compare/export/markdown?base=...&target=...` | Before-After 정량 비교 Markdown 리포트(`.md`) 다운로드 |

### 2.3 Overview 분석 · `GET /api/captures/{captureId}/overview`

```json
{
  "captureId": "20261224-133000-a1b2c3d4",
  "label": "checkout-before-fetch-join",
  "status": "COMPLETED",
  "completeness": "COMPLETE",
  "warnings": [],
  "pool": {
    "poolName": "HikariPool-1",
    "maxPoolSize": 10,
    "peakActiveLeases": 10,
    "observedPhysicalSessions": 10
  },
  "kpis": {
    "totalRequests": 1240,
    "totalAcquireAttempts": 1265,
    "failedAcquireAttempts": 18,
    "totalLeases": 1247,
    "openLeasesAtEnd": 0,
    "acquireWaitMs": { "p50": 12.4, "p95": 482.1, "p99": 910.5, "max": 1203.0 },
    "leaseDurationMs": { "p50": 45.2, "p95": 318.7, "p99": 612.4, "max": 890.1 },
    "lockWaitObservations": 142,
    "nPlusOneSuspectedLeases": 310,
    "osivExtendedLeases": 42,
    "nPlusOneSuspectedRequests": 305,
    "postTxIdleHoldLeases": 6,
    "repeatedAcquireRequests": 12,
    "concurrentLeaseRequests": 0,
    "externalIoInTxCalls": 40
  },
  "attributionBreakdown": [
    { "category": "JDBC_EXECUTE", "totalNanos": 41200000000, "ratio": 0.54 },
    { "category": "EXTERNAL_IO_OBSERVED", "totalNanos": 15200000000, "ratio": 0.20 },
    { "category": "NON_JDBC_RESIDUAL", "totalNanos": 6900000000, "ratio": 0.09 },
    { "category": "JDBC_COMMIT_ROLLBACK", "totalNanos": 9100000000, "ratio": 0.12 },
    { "category": "JDBC_OTHER", "totalNanos": 3800000000, "ratio": 0.05 },
    { "category": "UNKNOWN", "totalNanos": 0, "ratio": 0.0 }
  ],
  "topRoutes": [
    {
      "httpMethod": "POST",
      "route": "/api/orders/checkout",
      "requestCount": 420,
      "avgLeasesPerRequest": 1.02,
      "p95AcquireWaitMs": 540.3,
      "p95LeaseDurationMs": 390.8,
      "avgSqlPerLease": 14.2,
      "avgSqlPerRequest": 14.5
    }
  ],
  "connectionWarnings": [
    {
      "type": "EXTERNAL_IO_IN_TX",
      "route": "POST /api/orders/checkout",
      "requestCount": 40,
      "maxPerRequest": 1,
      "sampleLeaseId": 812,
      "target": "pay.example",
      "callCount": 40,
      "totalCallMs": 9120.0
    },
    {
      "type": "REPEATED_ACQUIRE",
      "route": "GET /api/recommendations",
      "requestCount": 12,
      "maxPerRequest": 38,
      "sampleLeaseId": 152,
      "target": null,
      "callCount": 0,
      "totalCallMs": 0.0
    }
  ]
}
```

- `nPlusOneSuspectedRequests`: 한 요청의 모든 Lease를 합쳐 같은 SQL이 임계치 이상 반복된 요청 수. 짧은 커넥션을 여러 번 빌리는 요청은 Lease 기준으로는 보이지 않는다.
- `osivExtendedLeases`: 트랜잭션이 끝난 뒤 **SQL을 실행한** Lease만 센다.
- `postTxIdleHoldLeases`: 트랜잭션이 끝난 뒤 SQL 없이 5ms 이상 쥐고 있던 Lease. OSIV와 구분하며 두 값은 겹치지 않는다.
- `connectionWarnings`: 커넥션 사용 경고. 유형마다 최대 10개이며 판정 기준은 [시스템 설계 7.5](system-design.md#75-커넥션-사용-경고)에 있다. `sampleLeaseId`는 가장 심한 사례의 Lease다.
- `warnings`: `코드` 또는 `코드:횟수` 문자열. `OBSERVATION_FAILED:n`은 Scree 측정 오류로 이벤트 n건을 잃어 캡처가 `INCOMPLETE`라는 뜻이다. `SQL_ANALYSIS_FAILED:n`은 실행은 기록했지만 SQL 식별자가 없는 건수이며 완전성은 유지된다.

### 2.4 커넥션 풀 타임라인 · `GET /api/captures/{captureId}/timeline`

**Query Parameters**
- `fromNanos`, `toNanos` (선택: SQLite 시간창 인덱스 조회)
- `route` (선택: 특정 라우트 필터)
- `pool` (선택: 멀티 DataSource 캡처 시 특정 커넥션 풀 이름 필터)
- `onlyContended` (선택: 락 관측 또는 긴 대기/점유/OSIV/커밋 후 유휴 Lease만)
- `limit` (기본 `2000`, 최대 `10000`)

**Response**
```json
{
  "captureDurationNanos": 30042000000,
  "window": { "fromNanos": 0, "toNanos": 30042000000 },
  "truncated": false,
  "availablePools": ["pool-primary", "pool-replica"],
  "lanes": [
    {
      "slotIndex": 0,
      "mysqlConnectionId": 42,
      "leases": [
        {
          "leaseId": 101,
          "acquireAttemptId": 101,
          "acquireStartNanos": 1200000000,
          "startOffsetNanos": 1245000000,
          "endOffsetNanos": 1590000000,
          "route": "POST /api/orders/checkout",
          "poolName": "pool-primary",
          "requestId": 88,
          "transactionId": 91,
          "txEndOffsetNanos": 1588000000,
          "leaseStatus": "CLOSED",
          "osivExtended": false,
          "postTxIdleHold": false,
          "hasLockWait": true,
          "slices": [
            { "category": "JDBC_EXECUTE", "startOffsetNanos": 1246000000, "endOffsetNanos": 1390000000 },
            { "category": "NON_JDBC_RESIDUAL", "startOffsetNanos": 1390000000, "endOffsetNanos": 1540000000 },
            { "category": "JDBC_COMMIT_ROLLBACK", "startOffsetNanos": 1540000000, "endOffsetNanos": 1588000000 },
            { "category": "JDBC_OTHER", "startOffsetNanos": 1588000000, "endOffsetNanos": 1590000000 }
          ]
        }
      ]
    }
  ],
  "failedAcquires": [
    {
      "acquireAttemptId": 244,
      "requestId": 210,
      "route": "POST /api/orders/checkout",
      "startOffsetNanos": 5100000000,
      "endOffsetNanos": 5600000000,
      "errorClass": "java.sql.SQLTransientConnectionException"
    }
  ],
  "pollGaps": [
    { "fromNanos": 12000000000, "toNanos": 12280000000 }
  ]
}
```

### 2.5 단일 Lease 상세 드릴다운 · `GET /api/captures/{captureId}/leases/{leaseId}`

반환 내용:
- Lease 기본 메타(`mysqlConnectionId`, `mysqlSessionStatus`, `acquiredRequestId`, `acquiredTransactionId`, `routeTemplate`, `leaseStatus`, `osivExtended`, `postTxIdleHold`, `hasLockWait`, `hasOverlappingEvents`, `callSite` — 50ms 이상 슬로우 Lease 시 `Class.method(File.java:line)`)
- 획득 시도 정보(`acquireWaitNanos`) 및 트랜잭션 요약(`transaction`: `managerType`, `outcome`, `start/end/durationNanos`)
- 배타적 시간 분해(`slices[]`) 및 합계 불변식 검증 결과(`slicesSumNanos`, `slicesExactMatch`)
- 해당 Lease 내 전체 `operations[]`(JDBC 호출 + 상관분석된 `EXTERNAL_IO` 외부 HTTP 호출 포함: `category`, `jdbcMethod`, `sqlFingerprint`, `sqlTemplate`, `start/end/duration`, `outcome`, `error?`)
- 연결된 락 관측 근거(`lockWaitEdges[]`, Blocker/Waiter 역할 및 `mappingStatus`)

### 2.6 락 경합 분석 · `GET /api/captures/{captureId}/locks`

```json
{
  "polling": {
    "enabled": true,
    "configuredIntervalMs": 50,
    "sampleCount": 598,
    "failedSampleCount": 0,
    "pollGaps": [{ "fromNanos": 12000000000, "toNanos": 12280000000 }]
  },
  "nodes": [
    { "nodeId": "lease:101", "kind": "LEASE", "leaseId": 101, "mysqlConnectionId": 42, "route": "POST /api/orders/checkout" },
    { "nodeId": "lease:95", "kind": "LEASE", "leaseId": 95, "mysqlConnectionId": 38, "route": "POST /api/orders/checkout" }
  ],
  "edges": [
    {
      "waiterNodeId": "lease:101",
      "blockerNodeId": "lease:95",
      "waiterMappingStatus": "MATCHED",
      "blockerMappingStatus": "MATCHED",
      "lockTable": "inventory",
      "lockIndex": "PRIMARY",
      "lockType": "RECORD",
      "lockMode": "X,REC_NOT_GAP",
      "observedSamples": 9,
      "firstObservedNanos": 1280000000,
      "lastObservedNanos": 1680000000
    }
  ],
  "rootBlockerNodeIds": ["lease:95"],
  "deadlockCycles": []
}
```

### 2.7 SQL 핫스팟 및 N+1 · `GET /api/captures/{captureId}/sql-hotspots`

**Query Parameters**: `sortBy`(`totalTime` | `count` | `p95` | `nPlusOne`), `nPlusOneThreshold`(기본 `5`)

```json
{
  "sqlFingerprintMode": "NORMALIZED",
  "hotspots": [
    {
      "sqlFingerprint": "a9f3c210e4b8120d",
      "sqlKind": "SELECT",
      "sqlTemplate": "SELECT * FROM order_items WHERE order_id = ?",
      "executionCount": 4200,
      "totalDurationMs": 14820.5,
      "avgDurationMs": 3.53,
      "p95DurationMs": 11.2,
      "maxPerLeaseRepeat": 24,
      "nPlusOneSuspectedLeases": 180,
      "maxPerRequestRepeat": 24,
      "nPlusOneSuspectedRequests": 178,
      "affectedRoutes": ["GET /api/orders"],
      "sampleLeaseIds": [12, 19, 34]
    }
  ]
}
```

### 2.8 Before-After 비교 · `GET /api/compare?base={baseId}&target={targetId}`

```json
{
  "base": { "captureId": "cap-before", "label": "before-fetch-join", "completeness": "COMPLETE" },
  "target": { "captureId": "cap-after", "label": "after-fetch-join", "completeness": "COMPLETE" },
  "kpiDiff": {
    "p95AcquireWaitMs": { "base": 482.1, "target": 14.3, "delta": -467.8, "deltaRatio": -0.97 },
    "p95LeaseDurationMs": { "base": 318.7, "target": 52.4, "delta": -266.3, "deltaRatio": -0.836 },
    "failedAcquireAttempts": { "base": 18, "target": 0, "delta": -18 },
    "lockWaitObservations": { "base": 142, "target": 12, "delta": -130 },
    "totalLeases": { "base": 1247, "target": 1240, "delta": -7 },
    "nPlusOneSuspectedLeases": { "base": 310, "target": 0, "delta": -310 },
    "osivExtendedLeases": { "base": 42, "target": 0, "delta": -42 },
    "nPlusOneSuspectedRequests": { "base": 305, "target": 0, "delta": -305 },
    "postTxIdleHoldLeases": { "base": 6, "target": 0, "delta": -6 },
    "repeatedAcquireRequests": { "base": 12, "target": 0, "delta": -12 },
    "concurrentLeaseRequests": { "base": 0, "target": 0, "delta": 0 },
    "externalIoInTxCalls": { "base": 40, "target": 0, "delta": -40 }
  },
  "attributionDiff": [
    { "category": "JDBC_EXECUTE", "baseRatio": 0.54, "targetRatio": 0.48, "baseTotalMs": 41200.0, "targetTotalMs": 9800.0 }
  ],
  "routeDiffs": [
    {
      "routeKey": "GET /api/orders",
      "baseP95LeaseMs": 290.4,
      "targetP95LeaseMs": 38.1,
      "baseAvgSqlPerLease": 21.0,
      "targetAvgSqlPerLease": 2.0,
      "baseAvgSqlPerRequest": 21.4,
      "targetAvgSqlPerRequest": 2.0
    }
  ],
  "sqlDiffs": [
    {
      "sqlFingerprint": "a9f3c210e4b8120d",
      "sqlTemplate": "SELECT * FROM order_items WHERE order_id = ?",
      "status": "REMOVED_IN_TARGET",
      "baseCount": 4200,
      "targetCount": 0,
      "baseTotalMs": 14820.5,
      "targetTotalMs": 0.0
    }
  ]
}
```

---

## 3. Real-Time WebSocket Streaming 계약 (`scree-server` → `scree-ui`)

- **Endpoint**: `ws://127.0.0.1:19420/ws/captures/{captureId}/live`
- **발행 주기**: `LIVE_TICK` 기준 250~500ms 단위 집계·배치 푸시 (단건 원시 이벤트는 직접 전송하지 않음)

### 3.1 메시지 유형

| `type` | 방향 | 발생 시점 및 역할 |
| --- | --- | --- |
| `SNAPSHOT` | Server → Client | 연결 직후 또는 재연결(`RESYNC`) 시 현재 캡처 상태·누적 KPI·최근 슬라이딩 윈도우(예: 최근 10초) 전달 |
| `LIVE_TICK` | Server → Client | 250~500ms 주기 라이브 KPI, 신규 완료 Lease/Slice 배치, 실패 획득, 신규 락 엣지 전달 |
| `ALERT` | Server → Client | 락 경합 급증, 큐 드롭 발생, N+1 임계치 초과, 커넥션 사용 경고(라우트마다 1회), 측정 실패(캡처 종료 시) 등 주의 이벤트 |
| `CAPTURE_COMPLETED` | Server → Client | 캡처 중지 + 잔여 Tail + SQLite 최종 확정 완료 알림 (UI가 전체 탐색 모드로 전환) |
| `CAPTURE_FAILED` | Server → Client | Target 오류, Writer 실패, Drain 타임아웃 등 비정상 종료 알림 |
| `RESYNC` | Client → Server | `seq` 번호 갭 감지 시 클라이언트가 `SNAPSHOT` 재전송 요청 |

### 3.2 `LIVE_TICK` 페이로드 예시

```json
{
  "type": "LIVE_TICK",
  "captureId": "20261224-133000-a1b2c3d4",
  "seq": 42,
  "windowNanos": { "from": 10000000000, "to": 10500000000 },
  "kpis": {
    "elapsedMs": 10500,
    "activeLeases": 9,
    "maxPoolSize": 10,
    "observedEvents": 18940,
    "droppedEvents": 0,
    "recentAcquireP95Ms": 412.6,
    "recentLeaseP95Ms": 288.4,
    "failedAcquiresDelta": 2,
    "lockWaitsDelta": 7
  },
  "newLeases": [
    {
      "leaseId": 312,
      "mysqlConnectionId": 42,
      "acquireStartNanos": 10020000000,
      "startOffsetNanos": 10065000000,
      "endOffsetNanos": 10390000000,
      "route": "POST /api/orders/checkout",
      "hasLockWait": true,
      "osivExtended": false,
      "postTxIdleHold": false,
      "slices": [
        { "category": "JDBC_EXECUTE", "startOffsetNanos": 10066000000, "endOffsetNanos": 10210000000 },
        { "category": "NON_JDBC_RESIDUAL", "startOffsetNanos": 10210000000, "endOffsetNanos": 10388000000 },
        { "category": "JDBC_COMMIT_ROLLBACK", "startOffsetNanos": 10388000000, "endOffsetNanos": 10390000000 }
      ]
    }
  ],
  "newFailedAcquires": [],
  "newLockEdges": [
    {
      "pollId": 210,
      "waiterConnId": 42,
      "blockerConnId": 38,
      "lockTable": "inventory",
      "lockMode": "X,REC_NOT_GAP"
    }
  ],
  "pollGaps": []
}
```

### 3.3 `ALERT` 및 `CAPTURE_COMPLETED` 예시

```json
{
  "type": "ALERT",
  "captureId": "20261224-133000-a1b2c3d4",
  "seq": 43,
  "severity": "WARN",
  "code": "EVENT_DROPPED",
  "message": "Target capture queue dropped 12 events. Completeness will be marked INCOMPLETE.",
  "atOffsetNanos": 10520000000
}
```

```json
{
  "type": "CAPTURE_COMPLETED",
  "captureId": "20261224-133000-a1b2c3d4",
  "seq": 120,
  "completeness": "COMPLETE",
  "summary": {
    "observedEvents": 48210,
    "writtenEvents": 48210,
    "droppedEvents": 0,
    "openLeases": 0
  }
}
```

### 3.4 재연결 및 백프레셔 규칙
- 서버는 연결별 유한 송신 버퍼를 둔다. 느린 클라이언트가 소비하지 못하면 오래된 `LIVE_TICK`을 병합/드롭하고 **Ingestion 파이프라인이나 다른 클라이언트는 절대 차단하지 않는다.**
- 모든 메시지는 캡처 내 단조 증가 `seq`를 포함한다. 클라이언트가 `seq != lastSeq + 1`을 감지하면 `{ "type": "RESYNC" }`를 보내 `SNAPSHOT`으로 상태를 복구한다.
- WebSocket 연결이 끊어졌을 때 클라이언트는 지수 백오프(0.5s → 1s → 2s → 최대 5s)로 재연결하며, 재연결 시 자동으로 `SNAPSHOT`을 수신한다.

---

## 4. 공통 오류 응답 규격

```json
{
  "errorCode": "CAPTURE_NOT_FOUND",
  "message": "Capture 'unknown-id' does not exist in local capture store.",
  "details": {}
}
```

| HTTP Status | 주요 `errorCode` |
| --- | --- |
| `400` | `INVALID_QUERY_PARAM`, `INVALID_CAPTURE_CONFIG`, `INVALID_CAPTURE_FILE` |
| `403` | `LOCALHOST_ONLY`, `CONTROL_DISABLED_IN_PROD`, `FORBIDDEN_ORIGIN` |
| `404` | `CAPTURE_NOT_FOUND`, `LEASE_NOT_FOUND` |
| `409` | `CAPTURE_ALREADY_RUNNING`, `NO_ACTIVE_CAPTURE` |
| `413` | `PAYLOAD_TOO_LARGE` |
| `502` | `TARGET_APP_UNREACHABLE` |
| `500` | `CAPTURE_PARSE_FAILED`, `STORAGE_ERROR` |

---

## 5. 독립 실행 CLI 계약 (`ScreeServerMain`)

`./gradlew :server:installDist`로 패키징되는 `scree` CLI는 웹 서버 외에도 오프라인 분석·비교·CI 게이트 서브커맨드를 제공한다.

| 명령 | 설명 | 종료 코드 |
| --- | --- | --- |
| `scree [serve] [--host] [--port] [--home] [--target] [--ui-dir]` | 로컬 웹 서버 및 WebSocket 허브 기동 (기본 `127.0.0.1:19420`) | `0` (정상 종료) / `2` (인자 오류) |
| `scree analyze <events.jsonl> [--format text\|json\|md] [--output <file>]` | 단일 `events.jsonl` 오프라인 분석 및 리포트 출력 | `0` / `2` |
| `scree compare <base.jsonl> <target.jsonl> [--format text\|json\|md] [--output <file>]` | 두 `events.jsonl`의 Before-After 정량 비교 | `0` / `2` |
| `scree check <events.jsonl> [--max-p95-wait-ms N] [--max-p95-hold-ms N] [--max-failed-acquires N] [--max-n-plus-one N] [--max-n-plus-one-requests N] [--max-osiv N] [--max-post-tx-idle N] [--max-lock-waits N] [--max-repeated-acquire-requests N] [--max-concurrent-lease-requests N] [--max-external-io-in-tx N] [--require-complete] [--format text\|json]` | CI 회귀 게이트 평가 | `0` (통과) / `1` (임계치 위반) / `2` (인자 오류) |
