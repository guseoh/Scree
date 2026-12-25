# Phase 2 해설 · 실시간 Tail Ingest, 내장 SQLite WAL과 배타적 시간 분해

Phase 1이 대상 Spring Boot JVM 안에서 이벤트를 가볍게 만들어 `events.jsonl`에 배치 flush하는 수집기였다면, Phase 2는 그 파일을 받아 **① 실시간으로 읽어 들이고(`JsonlTailIngester`), ② 쓰기와 읽기가 충돌하지 않는 내장 DB에 적재하며(`SqliteCaptureStore`), ③ 커넥션 점유 시간을 1나노초의 오차도 없이 분해하고(`TemporalAttributionEngine`), ④ N+1·OSIV·튜닝 전후를 계산하는(`CaptureAnalyzer` · `CompareEngine`) 두뇌**를 구현한 단계입니다.

이 글에서는 실제 병합된 코드를 중심으로, **왜 스위프 라인으로 겹침을 `UNKNOWN`으로 쪼개는지, SQLite WAL에서 단일 Writer와 다중 Reader가 어떻게 공존하는지, 왜 Tail러가 문자열이 아니라 `byte[]`에서 `0x0A`를 찾아야 하는지**를 설명합니다.

---

## 1. 이 단계에서 해결하려는 문제

수집된 JSONL 파일은 그냥 타임스탬프가 찍힌 이벤트 줄들의 모음일 뿐입니다. 이 원시 데이터만으로는 개발자가 묻는 핵심 질문에 곧바로 답할 수 없습니다.

1. **시간 중복과 누락 문제**: 커넥션 하나가 450ms 동안 점유됐을 때, SQL 실행 시간과 커밋 시간을 단순히 더해버리면 만약 겹침이나 이상 이벤트가 있을 때 합계가 450ms를 넘겨 버립니다. 반대로 이벤트 드롭이 발생한 불완전 캡처에서 빈 시간을 무작정 "외부 API 대기"로 단정하면 거짓 진단이 됩니다.
2. **실시간 적재 중 파일 깨짐 문제**: Target JVM이 `events.jsonl`의 끝에 줄을 쓰는 바로 그 순간 `scree-server`가 파일을 읽으면, JSON 줄이 반쯤 잘려 있거나 심지어 **UTF-8 한글 3바이트 문자 중간이 잘린 채** 읽힐 수 있습니다.
3. **쓰기와 읽기의 동시성 · 대용량 줌 성능**: 실시간으로 초당 수백~수천 건이 들어오는 와중에 브라우저가 타임라인 시간창 확대(`/timeline?from&to`)를 요청할 때, 매번 파일 전체를 파싱하거나 쓰기 락 때문에 조회가 멈추면 웹 프로파일러로서 사용성이 무너집니다.
4. **모듈 의존성 오염**: 분석 엔진(`analyzer`)이 Spring이나 Connector/J, SQLite 드라이버에 의존하면 순수 오프라인 분석이나 향후 PostgreSQL 교체 가능성이 사라집니다.

Phase 2에서는 **`analyzer`(순수 분석 엔진)**와 **`server`(Repository 추상화 + SQLite WAL + Tail Ingester)** 두 모듈로 이 네 가지 문제를 깔끔하게 분리해 해결했습니다.

---

## 2. 꼭 알아야 할 핵심 개념과 실제 코드

### 2.1 스위프 라인 배타적 시간 분해 (`TemporalAttributionEngine`)

완전한 Lease `[leaseStart, leaseEnd)` 안에서 모든 슬라이스의 합은 반드시 Lease 전체 길이와 정확히 같아야 합니다.

$$\sum_{k} \text{duration}(S_k) = \text{leaseEnd} - \text{leaseStart}$$

이때 발생할 수 있는 세 가지 상황을 규칙으로 고정했습니다.

```text
Case A · 정상 완전 캡처 (COMPLETE)
Lease [100 ────────────────────────────────────────────────────── 500)
Ops         [110──210 EXEC]           [410─460 COMMIT]    [490─500 CLOSE]
Slices [RES][──── EXEC ───][─── RES ──][── COMMIT ───][RES][OTHER]
Sum = 10 + 100 + 200 + 50 + 30 + 10 = 400ms (정확!)

Case B · 불완전 캡처 (INCOMPLETE — 드롭/미반납 존재)
Lease [100 ──────────────────────── 300)
Ops              [150─200 EXEC]
Slices [UNKNOWN ][─── EXEC ───][UNKNOWN]   <- 드롭된 SQL일 수 있으므로 비-JDBC라 단정하지 않음!

Case C · 비정상 겹침 (OVERLAPPING_EVENTS)
Lease [100 ──────────────────────────────────── 400)
Op1   [100 ────────── 250 EXEC]
Op2              [200 ─────────── 320 EXEC]
Slices [100─200 EXEC][200─250 UNKNOWN][250─320 EXEC][320─400 RES]
                      ↑ 중복 합산 금지! 겹친 [200, 250)만 UNKNOWN으로 분리
```

실제 구현([TemporalAttributionEngine.java](../../analyzer/src/main/java/io/github/guseoh/scree/analyzer/TemporalAttributionEngine.java))입니다.

```java
AttributionCategory gapCategory = captureComplete
        ? AttributionCategory.NON_JDBC_RESIDUAL
        : AttributionCategory.UNKNOWN;

// 1) Lease 경계로 클리핑 후 시작(동률 시 종료) 오름차순 정렬
for (JdbcOperationRecord op : operations) {
    long s = Math.max(leaseStart, op.startOffsetNanos());
    long e = Math.min(leaseEnd, op.endOffsetNanos());
    if (e > s) {
        clipped.add(new Span(s, e, mapCategory(op.category()), op.eventId()));
    }
}
clipped.sort(Comparator.comparingLong(Span::start).thenComparingLong(Span::end));

// 2) 스위프 라인 순회
for (Span span : clipped) {
    if (span.start() > cursor) {
        built.add(new MutableSlice(cursor, span.start(), gapCategory, null));
        cursor = span.start();
    }
    if (span.start() < cursor) {
        hasOverlap = true;
        long overlapEnd = Math.min(cursor, span.end());
        markOverlapUnknown(built, span.start(), overlapEnd); // 겹친 하위 구간만 UNKNOWN으로 재작성
        if (span.end() > cursor) {
            built.add(new MutableSlice(cursor, span.end(), span.category(), span.eventId()));
            cursor = span.end();
        }
    } else {
        built.add(new MutableSlice(span.start(), span.end(), span.category(), span.eventId()));
        cursor = span.end();
    }
}
if (cursor < leaseEnd) {
    built.add(new MutableSlice(cursor, leaseEnd, gapCategory, null));
}
```

특히 `markOverlapUnknown()`은 이미 들어간 슬라이스 중 겹친 부분 `[ovStart, ovEnd)`만 잘라내어 앞/중간(`UNKNOWN`)/뒤로 다시 쓰기 때문에, **내부에 완전히 포함된 겹침**(`Op1=[100,250)`, `Op3=[120,140)`)에서도 `[120,140)` 20ns만 정확히 `UNKNOWN`으로 바뀝니다.

### 2.2 바이트 오프셋 + UTF-8 안전 `JsonlTailIngester`

`BufferedReader.readLine()`으로 실시간 append 중인 파일을 읽으면 치명적인 함정이 있습니다. 파일 끝에 개행(`\n`)이 아직 안 쓰였는데 `readLine()`이 그 잘린 줄을 그대로 반환해 JSON 파싱이 터지거나, 한글 3바이트 문자(`체` = `EC B2 B4`)가 2바이트만 디스크에 내려간 상태에서 `UTF-8` 디코딩이 깨진 문자(``)로 바꿔버립니다.

[JsonlTailIngester.java](../../server/src/main/java/io/github/guseoh/scree/server/ingest/JsonlTailIngester.java)는 **`FileChannel`에서 원시 바이트로 읽고 `0x0A`(`\n`) 바이트를 만났을 때만 UTF-8로 디코딩**합니다.

```mermaid
flowchart LR
  File["events.jsonl (append 중)"] --> FC["FileChannel.position(fileOffset)"]
  FC --> Scan["바이트 단위 0x0A('\n') 스캔"]
  Scan -->|"개행 전"| Buf["partialBuffer (미완성 꼬리 보존)"]
  Scan -->|"개행 도착"| Decode["UTF-8 디코딩 -> JsonlEventParser"]
  Decode --> Batch["saveIngestBatch() + ingest_checkpoints.byte_offset"]
  Batch --> Hook["onBatch 콜백 (Phase 4 LiveTickAggregator 연결점)"]
```

실제 핵심 루프입니다.

```java
try (FileChannel channel = FileChannel.open(eventsPath, StandardOpenOption.READ)) {
    long size = channel.size();
    if (size <= fileOffset) {
        return false;
    }
    channel.position(fileOffset);
    while (channel.read(chunk) > 0) {
        chunk.flip();
        while (chunk.hasRemaining()) {
            byte b = chunk.get();
            fileOffset++;
            if (b == '\n') {
                byte[] lineBytes = partialBuffer.toByteArray();
                partialBuffer.reset();
                int len = lineBytes.length;
                if (len > 0 && lineBytes[len - 1] == '\r') {
                    len--; // Windows CRLF 대응
                }
                if (len == 0) {
                    committedOffset = fileOffset;
                    continue;
                }
                String line = new String(lineBytes, 0, len, StandardCharsets.UTF_8);
                ScreeEvent event = JsonlEventParser.parseLine(line);
                if (event instanceof CaptureStartEvent startEvent) {
                    store.upsertCaptureStart(startEvent, eventsPath);
                }
                pending.add(event);
                lastEventId = Math.max(lastEventId, event.eventId());
                committedOffset = fileOffset; // 완전한 줄을 처리한 뒤에만 커밋 오프셋 전진
                if (event instanceof CaptureEndEvent) {
                    sawEnd = true;
                }
                if (pending.size() >= maxBatchSize) {
                    flushPending(pending);
                }
            } else {
                partialBuffer.write(b);
            }
        }
        chunk.clear();
    }
}
```

이 설계의 강점은 **서버 재시작 안전성**입니다. 만약 캡처 도중 `scree-server`가 꺼졌다 켜지면, 생성자가 `store.findCheckpoint(captureId)`에서 마지막으로 SQLite에 커밋된 `committedOffset`을 읽어 정확히 그 바이트부터 다시 읽습니다. 게다가 모든 테이블이 `(capture_id, event_id)` 복합 기본 키 + `INSERT OR IGNORE`로 되어 있어, 중복 줄을 다시 읽더라도 데이터가 절대 2배로 쌓이지 않습니다.

### 2.3 SQLite WAL 단일 Writer + 다중 Reader 분리 (`SqliteCaptureStore`)

SQLite를 웹 백엔드에서 쓸 때 `SQLITE_BUSY` 에러를 만나는 가장 흔한 이유는 여러 요청 스레드가 각자 쓰기 커넥션으로 동시에 `INSERT`를 날리기 때문입니다. [SqliteCaptureStore.java](../../server/src/main/java/io/github/guseoh/scree/server/store/SqliteCaptureStore.java)는 **쓰기와 읽기를 커넥션 레벨에서 물리적으로 분리**했습니다.

```java
private static void applyWriterPragmas(Connection conn) throws SQLException {
    try (Statement stmt = conn.createStatement()) {
        stmt.execute("PRAGMA journal_mode = WAL");    // 쓰기/읽기 병행 허용
        stmt.execute("PRAGMA synchronous = NORMAL");  // WAL 모드 성능·안전 균형
        stmt.execute("PRAGMA busy_timeout = 5000");   // 짧은 경합 대기
        stmt.execute("PRAGMA foreign_keys = ON");     // CASCADE 삭제 보장
        stmt.execute("PRAGMA cache_size = -64000");   // 64MB 페이지 캐시
        stmt.execute("PRAGMA temp_store = MEMORY");   // 집계 임시 테이블 메모리 처리
    }
}

private static void applyReaderPragmas(Connection conn) throws SQLException {
    try (Statement stmt = conn.createStatement()) {
        stmt.execute("PRAGMA busy_timeout = 5000");
        stmt.execute("PRAGMA query_only = ON");       // 읽기 전용 스냅샷 강제
        stmt.execute("PRAGMA foreign_keys = ON");
    }
}
```

- `writer` 커넥션 **1개**: 오직 `synchronized (writerLock)` 내부의 배치 트랜잭션(`autoCommit = false` → `addBatch()` → `executeBatch()` → `commit()`)에만 사용합니다.
- `readerPool` 커넥션 **4개**: `query_only = ON` 읽기 전용 커넥션을 `ArrayBlockingQueue`에서 대여/반납해 Overview · Timeline · Lease Detail · Compare 조회가 Ingest 쓰기를 기다리지 않고 동시에 실행됩니다.
- `close()`: 종료 시 `allReaders`의 모든 커넥션과 `writer`를 명시적으로 닫아 Windows 환경에서 `-wal`/`-shm` 파일 잠금이 남지 않도록 했습니다.

### 2.4 OSIV 확장 감지 · N+1 탐지 · Before-After 비교

[CaptureAnalyzer.java](../../analyzer/src/main/java/io/github/guseoh/scree/analyzer/CaptureAnalyzer.java)의 OSIV 확장 감지 로직은 트랜잭션 종료 시점과 실제 커넥션 반납 시점의 간극을 봅니다.

```java
private static boolean detectOsivExtended(Long acquiredTxId,
                                          Map<Long, Long> txTerminalNanos,
                                          long leaseEnd,
                                          List<LeaseTimeSliceRecord> slices,
                                          List<JdbcOperationRecord> ops) {
    if (acquiredTxId == null) {
        return false;
    }
    Long txEnd = txTerminalNanos.get(acquiredTxId);
    if (txEnd == null || txEnd >= leaseEnd) {
        return false;
    }
    // 1) 트랜잭션 종료(AFTER_COMMIT/ROLLBACK) 이후 transactionId == null 상태로 실행된 SQL(지연 로딩 등)
    for (JdbcOperationRecord op : ops) {
        if ("JDBC_EXECUTE".equals(op.category()) && op.transactionId() == null && op.startOffsetNanos() >= txEnd) {
            return true;
        }
    }
    // 2) 트랜잭션 종료 이후에도 close()되지 않고 남은 NON_JDBC_RESIDUAL 구간
    for (LeaseTimeSliceRecord slice : slices) {
        if (slice.attribution() == AttributionCategory.NON_JDBC_RESIDUAL
                && slice.endOffsetNanos() > txEnd
                && slice.durationNanos() > 0L) {
            return true;
        }
    }
    return false;
}
```

N+1 탐지는 `sqlFingerprint`별로 각 `leaseId` 안에서의 반복 횟수를 세어, 임계치(기본 5회) 이상이면 `nPlusOneSuspectedLeases`에 포함합니다. 그리고 [CompareEngine.java](../../analyzer/src/main/java/io/github/guseoh/scree/analyzer/CompareEngine.java)는 두 캡처의 KPI, 원인 비중, 라우트 평균 SQL 수, SQL Fingerprint 변화 상태를 한 번에 계산합니다.

| `SqlDiffStatus` | 판정 조건 | 의미 |
| --- | --- | --- |
| `REMOVED_IN_TARGET` | Base에만 존재 | N+1 쿼리 제거 성공 (예: Fetch Join 적용) |
| `NEW_IN_TARGET` | Target에만 존재 | 새로 추가된 조인/배치 쿼리 |
| `IMPROVED` | `targetMs < baseMs * 0.95` | 총 소요 시간 5% 이상 단축 |
| `REGRESSED` | `targetMs > baseMs * 1.05` | 총 소요 시간 5% 이상 악화 |
| `UNCHANGED` | 그 외 (`±5%` 이내) | 유의미한 변화 없음 |

---

## 3. 설계 선택과 트레이드오프

### 3.1 `CaptureStore` 추상화 + 9개 복합 인덱스 전략

`SqliteCaptureStore`를 직접 노출하지 않고 `CaptureStore` 인터페이스로 감싸서, 추후 대용량·다중 사용자 환경이 필요해지면 PostgreSQL 구현체만 추가해 교체할 수 있습니다. 물리 스키마의 핵심 복합 인덱스는 조회 패턴에 1:1로 맞췄습니다.

| 조회 API / 시나리오 | 인덱스 | 선정 이유 |
| --- | --- | --- |
| 타임라인 시간창 줌 (`/timeline?from&to`) | `idx_leases_time (capture_id, start_offset_nanos, end_offset_nanos)` | 전체 중 현재 줌 영역만 범위 스캔 |
| 물리 세션/슬롯 레인 정렬 | `idx_leases_session_time (capture_id, mysql_connection_id, start_offset_nanos)` | 레인별 시간순 정렬 및 락 교차 매핑 |
| 실패 획득 마커 | `idx_acquire_outcome_time (capture_id, outcome, start_offset_nanos)` | 타임아웃/실패만 즉시 추출 |
| 단일 Lease 드릴다운 | `idx_jdbc_ops_lease_time (capture_id, lease_id, start_offset_nanos)` | 특정 Lease의 SQL 목록 시간순 조회 |
| SQL 핫스팟 / 역추적 | `idx_jdbc_ops_fingerprint (capture_id, sql_fingerprint)` | 패턴별 반복 횟수·샘플 Lease 조회 |
| 락 경합 양방향 조회 | `idx_lock_edges_{poll,waiter,blocker}` | 폴링 회차 및 Waiter/Blocker Lease 연결 |

### 3.2 종료 시점 `finalizeCapture()`에서 파생 테이블 재작성 vs 증분 계산

실시간 스트리밍 중에는 `saveIngestBatch()`가 원시 이벤트(`http_requests`, `acquire_attempts`, `jdbc_operations`, `lock_poll_samples`)를 빠르게 쌓아두고, `CAPTURE_END`에 도달했을 때 `finalizeCapture()`가 `CaptureAnalyzer.analyzeFile(eventsPath)`의 정확한 결과를 단일 트랜잭션으로 확정합니다.
- **장점**: 비동기 큐 순서가 뒤바뀌어 도착한 이벤트(예: `LEASE_RELEASE`가 `JDBC_EXECUTE`보다 먼저 줄에 쓰인 경우)나 캡처 말미의 OSIV/락 매핑까지 **100% 정확한 최종 결과**를 보장합니다. `reindex()`도 같은 경로를 재사용하므로 코드가 단순합니다.
- **감수하는 트레이드오프**: 캡처 종료 직후 `events.jsonl` 전체를 1회 다시 읽어 확정하는 시간이 수십~수백 ms 걸립니다(수십만 건 미만 단기 부하 테스트에서는 체감 지연이 매우 작습니다).

---

## 4. 실제 구현 구조와 모듈 의존 그래프

```mermaid
flowchart TB
  core["core (순수 Java: ScreeEvent v2, SqlNormalizer)"]
  capture["capture (JDBC/Tx/HTTP, Lock-Free Writer, Control API)"]
  analyzer["analyzer (JsonlEventParser, TemporalAttributionEngine, CaptureAnalyzer, CompareEngine, PerfettoExporter)"]
  server["server (CaptureStore, SqliteCaptureStore WAL, JsonlTailIngester)"]

  capture --> core
  analyzer --> core
  server --> core
  server --> analyzer
```

| 모듈 | 핵심 파일 | 책임 |
| --- | --- | --- |
| `analyzer` | `JsonlEventParser.java` | 스키마 v2 전 12종 + v1 하위 호환 파싱 |
| `analyzer` | `TemporalAttributionEngine.java` | 스위프 라인 배타적 시간 분해 + 겹침 `UNKNOWN` 분리 |
| `analyzer` | `CaptureAnalyzer.java` | 요청/Tx/세션/Lease 복원, OSIV 감지, N+1 집계, 락 매핑, `peakActive` |
| `analyzer` | `CompareEngine.java` | KPI / 원인 비중 / 라우트 / SQL Fingerprint Before-After 비교 |
| `analyzer` | `PerfettoExporter.java` | 보조 Perfetto Trace Event Format JSON 내보내기 |
| `server` | `CaptureStore.java`, `StoreModels.java` | DB 교체 가능한 저장소 계약 및 조회 DTO |
| `server` | `SqliteCaptureStore.java` | SQLite WAL 12테이블 + 9인덱스, 단일 Writer / 4 Reader 분리 |
| `server` | `JsonlTailIngester.java` | `FileChannel` 바이트 오프셋 tailing, Partial Line 안전 버퍼, 체크포인트 복구 |

---

## 5. 검증 결과 및 시행착오·관찰 기록

- **첫 실행 통과**: `.\gradlew.bat --no-daemon build :testbed:compileIntegrationTestJava`가 컴파일 오류·테스트 실패 없이 45초 만에 통과했습니다.
  - `:analyzer:test` 7건 통과 (`JsonlEventParserTest` 2, `TemporalAttributionEngineTest` 4, `CaptureAnalyzerAndCompareTest` 1)
  - `:server:test` 4건 통과 (`SqliteCaptureStoreTest` 2, `JsonlTailIngesterTest` 2)
  - 특히 `JsonlTailIngesterTest.handlesPartialUtf8MultibyteLinesAndCheckpointRestartIdempotently`에서 한글 라벨 `"체크아웃-부하"`의 **멀티바이트 중간 바이트를 의도적으로 잘라 쓴 뒤** 나머지 바이트를 append해도 깨짐 없이 복원되고, 새 Ingester 인스턴스가 SQLite 체크포인트에서 이어받아 정확히 `COMPLETED`로 종료됨을 증명했습니다.
- **실제 확인한 Java 25 관찰 사항**: Spring Boot 4.1.0 BOM 환경에서 `org.xerial:sqlite-jdbc`는 `3.53.2.0`으로 해석됐으며, `SQLiteJDBCLoader` 네이티브 로딩 시 Java 25 restricted method 경고가 출력됩니다. Phase 4 CLI 실행 스크립트에 `--enable-native-access=ALL-UNNAMED`를 추가할 예정입니다.
- **상세 증거**: [results/phase-02.md](../../results/phase-02.md)

---

## 6. 기술 블로그 추천 주제 & 글 구성 초안

### 주제 1. *"시간 구간 겹침을 거짓 없이 다루는 법 — 스위프 라인 기반 배타적 시간 분해(Temporal Attribution)"*
- **핵심 메시지**: 커넥션 점유 시간 분해에서 중복 합산과 임의 추정을 없애려면, 스위프 라인 + 경계 클리핑 + `UNKNOWN` 재작성으로 `sum(slice) == leaseDuration` 불변식을 코드로 강제해야 한다.
- **블로그에 바로 넣을 자료**: 2.1절 Case A/B/C 그림 + `TemporalAttributionEngine.attribute()` 및 `markOverlapUnknown()` 실제 코드 + `TemporalAttributionEngineTest` 케이스.
- **권장 목차**:
  1. 단순 합산이 프로파일러를 거짓말쟁이로 만드는 순간
  2. `COMPLETE` vs `INCOMPLETE`에서 빈 시간을 다르게 해석하는 이유
  3. 스위프 라인과 겹침 구간 `UNKNOWN` 분리 구현
  4. 합계 불변식을 단위 테스트로 증명하기

### 주제 2. *"자바에서 SQLite로 실시간 대시보드 백엔드 만들기 — WAL 모드, 단일 Writer, 다중 Reader 설계"*
- **핵심 메시지**: 로컬 도구에 무거운 Docker DB를 띄우지 않아도 SQLite WAL + 단일 Writer/다중 Reader 커넥션 분리 + 배치 트랜잭션이면 실시간 적재와 웹 UI 조회가 잠금 경합 없이 공존한다.
- **블로그에 바로 넣을 자료**: 2.3절 PRAGMA 설정 코드 + 3.1절 9개 복합 인덱스 매핑표 + Writer(20배치) vs 4 Reader(160회 조회) 동시성 테스트 결과 + Java 25 `--enable-native-access` 팁.
- **권장 목차**:
  1. "SQLite는 쓰기 중 읽기가 막힌다"는 반쪽짜리 오해 — `WAL` 동작 원리
  2. `SQLITE_BUSY`를 구조적으로 없애는 단일 Writer + 읽기 전용 Reader 풀
  3. 조회 패턴에 1:1로 맞춘 복합 인덱스 설계와 Windows 파일 잠금 해제 주의점
  4. 향후 PostgreSQL 교체를 위한 `CaptureStore` 추상화

### 주제 3. *"UTF-8 멀티바이트가 잘려도 절대 깨지지 않는 JSONL 실시간 Tailer 구현기"*
- **핵심 메시지**: append 중인 로그 파일을 `readLine()`으로 읽으면 잘린 JSON과 깨진 한글이 터진다. `FileChannel` 바이트 오프셋 + `0x0A` 선분할 + 멱등 체크포인트로 안전하게 실시간 파이프라인을 만드는 방법을 소개한다.
- **블로그에 바로 넣을 자료**: 2.2절 흐름도 Mermaid + `pollOnce()` 실제 코드 + `"체크아웃-부하"` 바이트 중간 절단 테스트 사례.
- **권장 목차**:
  1. `BufferedReader.readLine()`이 실시간 Tail에서 깨지는 이유
  2. 바이트 단위 `\n` 스캔 후 UTF-8 디코딩하기 (CRLF 처리 포함)
  3. 체크포인트(`ingest_checkpoints`)와 복합 PK 멱등성으로 재시작 복구 구현하기
  4. `CaptureSession` → `events.jsonl` → `JsonlTailIngester` → SQLite E2E 검증
