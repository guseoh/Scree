# Phase 1 해설 · JDBC 계측, Lock-Free 버퍼, SQL 정규화와 동적 캡처 제어

Phase 0에서 전체 아키텍처와 설계 계약을 확정했다면, Phase 1은 그 설계를 **대상 Spring Boot JVM 안에서 실제로 돌아가는 수집기(`scree-core` + `scree-capture`)**로 옮기는 단계입니다. 이 글에서는 단순한 기능 목록이 아니라, 왜 전역 `synchronized` 락을 걷어냈는지, 64비트 CAS 상태 워드는 어떻게 레이스 없이 동작하는지, SQL 정규화는 어떤 함정을 피해야 하는지, 그리고 동적 Start/Stop 제어 API에 왜 3중 안전 가드를 걸었는지를 **실제 병합된 코드와 Before/After 비교, 시각 다이어그램**으로 설명합니다.

---

## 1. 이 단계에서 해결하려는 문제

PR #2로 병합된 초기 Slice 1 구현(`4fb099f`)은 *"실제 HikariCP와 MySQL 8.4.9 위에서 요청·트랜잭션·Lease·반납을 연결해 JSONL로 남긴다"*는 핵심 가설을 증명했습니다. 하지만 확대 MVP(실시간 스트리밍 + 웹 UI + SQL/N+1 분석 + 다회 캡처)로 넘어가기 전에, Slice 1 초안에는 네 가지 구조적 한계가 남아 있었습니다.

| 영역 | Slice 1 초안 (`4fb099f`) | Phase 1 고도화 (`08fbe56`) | 해결하려는 문제 |
| --- | --- | --- | --- |
| Hot Path 동시성 | `synchronized (gate)` 2회 획득 + `LinkedHashMap` | 64비트 `AtomicLong` CAS + `publishing` 보호막 + 불변 `record` | 부하 테스트에서 프로파일러 자신이 락 경합을 일으키는 관측자 효과 제거 |
| 이벤트 스키마 | `capture` 내부 `Map<String, Object>` (v1) | 순수 Java `core` 모듈 `ScreeEvent` sealed interface 12종 (v2) | 컴파일 타임 계약 공유 (`analyzer`/`server`에서 Servlet/JDBC 의존성 제거) |
| SQL 패턴 식별 | SQL 문자열 완전 제외 (`jdbcMethod`만 기록) | `SqlNormalizer` (`NORMALIZED` / `HASH_ONLY` / `OFF`) | 민감 리터럴은 가리고 N+1·느린 쿼리·핫 로우 원인 패턴 식별 |
| 파일 flush · 제어 | 앱 시작~종료 단일 세션, 단건 쓰기 | `150ms`/`256건` 배치 flush + `CaptureController` + `CaptureControlFilter` | 앱 재시작 없는 피크 구간 다회 캡처 + Phase 2 실시간 Tail 기반 확보 |

Phase 1의 목표는 이 네 가지를 모두 해결해 **Phase 2(실시간 Tail + SQLite WAL + Analyzer)**와 **Phase 4(WebSocket + 웹 UI)**가 안심하고 올라설 수 있는 단단한 수집기 기반을 완성하는 것입니다.

---

## 2. 꼭 알아야 할 핵심 개념

### 2.1 JDBC 프록시 경계와 `unwrap` / `Statement.getConnection()`의 함정

Spring 애플리케이션이 `DataSource.getConnection()`을 호출하면 실제로는 HikariCP가 만든 `ProxyConnection`이 반환됩니다. Scree의 `InstrumentedDataSource`는 그 위에 한 겹 더 얇은 JDK 동적 프록시(`JdbcLease`)를 씌웁니다.

여기서 JDBC 래퍼를 직접 만들 때 반드시 지켜야 하는 계약이 세 가지 있습니다.

1. **`Statement.getConnection()` 복귀 경로**: Spring이나 Hibernate는 `statement.getConnection()`으로 원래 커넥션을 다시 꺼내 쓰는 경우가 있습니다. 이 호출이 내부 `delegate`(HikariCP 커넥션)를 그대로 돌려주면, 그 이후의 `commit()`이나 `close()`가 Scree 래퍼를 우회해 **Lease가 영원히 열린 상태(`openLeases > 0`)**로 남습니다.
2. **`equals`, `hashCode`, `toString`**: 동적 프록시에서 `Object` 메서드를 그대로 위임하면 `proxy.equals(proxy)`가 `false`가 되거나 컬렉션 키로 쓸 때 깨집니다. 프록시 자신의 아이덴티티로 처리해야 합니다.
3. **`unwrap` / `isWrapperFor`와 예외 보존**: `JdbcConnection.class` 같은 벤더 인터페이스를 요구할 때 위임하고, 리플렉션(`Method.invoke`)이 예외를 `InvocationTargetException`으로 감싸 던지는 것을 벗겨 **원래 `SQLException` 타입·SQLState·vendorCode를 그대로 전파**해야 합니다.

실제 구현([JdbcLease.java](../../capture/src/main/java/io/github/guseoh/scree/capture/JdbcLease.java))은 다음과 같습니다.

```java
private Statement wrapStatement(Statement statement, Connection applicationConnection, NormalizedSql preparedSql) {
    Class<?> api = switch (statement) {
        case CallableStatement ignored -> CallableStatement.class;
        case PreparedStatement ignored -> PreparedStatement.class;
        default -> Statement.class;
    };
    return (Statement) Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api}, (proxy, method, args) -> {
        String name = method.getName();
        if (name.startsWith("execute")) {
            NormalizedSql sql = preparedSql != null ? preparedSql : extractNormalizedSql(args);
            return observe(statement, method, args, "JDBC_EXECUTE", sql);
        }
        Object result = invokeWrapper(proxy, statement, method, args);
        // 내부 delegate가 새어 나가면 이후 close()가 래퍼를 우회하므로 반드시 프록시를 반환한다.
        if ("getConnection".equals(name) && result == delegate) {
            return applicationConnection;
        }
        return result;
    });
}

private static Object invokeWrapper(Object proxy, Object target, Method method, Object[] args) throws Throwable {
    String name = method.getName();
    if (method.getDeclaringClass() == Object.class) {
        return switch (name) {
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            default -> "Scree JDBC wrapper";
        };
    }
    if (("unwrap".equals(name) || "isWrapperFor".equals(name))
            && args[0] instanceof Class<?> type && type.isInstance(proxy)) {
        return "unwrap".equals(name) ? proxy : true;
    }
    return invokeDelegate(target, method, args);
}

private static Object invokeDelegate(Object target, Method method, Object[] args) throws Throwable {
    try {
        return method.invoke(target, args);
    } catch (InvocationTargetException invocation) {
        throw invocation.getCause(); // 원래 SQLException 타입·SQLState 보존
    }
}
```

### 2.2 무왕복 물리 세션 ID (`JdbcConnection.getId()`)

MySQL 락 테이블은 논리 `leaseId`가 아니라 물리 세션 ID(`CONNECTION_ID()`)만 알고 있습니다. 가장 단순한 방법은 획득 직후 `SELECT CONNECTION_ID()`를 실행하는 것이지만, 부하 테스트 중 매 획득마다 DB 네트워크 왕복을 1회 추가하는 것은 명백한 관측자 효과입니다.

| 방식 | DB 네트워크 왕복 | 서버 `general_log` 증가 | 드라이버 의존성 | 비고 |
| --- | --- | --- | --- | --- |
| `SELECT CONNECTION_ID()` | 획득당 +1회 | +1 명령 | 없음 (표준 SQL) | 부하 테스트 지연·부하 왜곡 |
| `unwrap(JdbcConnection.class).getId()` | **0회 (메모리 읽기)** | **0 명령** | Connector/J 내부 인터페이스 | 실패 시 `UNAVAILABLE` 폴백 |

MySQL Connector/J는 TCP 연결 핸드셰이크 때 이미 서버로부터 받은 연결 ID를 메모리에 보관하고 있습니다. 실제 구현([ConnectorJSessionId.java](../../capture/src/main/java/io/github/guseoh/scree/capture/ConnectorJSessionId.java))은 20줄로 매우 간결합니다.

```java
final class ConnectorJSessionId {
    private ConnectorJSessionId() {}

    static OptionalLong read(Connection connection) {
        try {
            long id = connection.unwrap(JdbcConnection.class).getId();
            return id > 0 ? OptionalLong.of(id) : OptionalLong.empty();
        } catch (SQLException | RuntimeException unavailable) {
            return OptionalLong.empty();
        }
    }
}
```

실제 MySQL 8.4.9 검증에서 `ConnectorJSessionId.read(held)`를 2회 연속 호출했을 때 `mysql.general_log` 명령 수와 `performance_schema.socket_summary_by_instance` 양방향 바이트 증가량이 모두 **0**이었고, 같은 연결에서 실행한 `SELECT 1` 양성 대조군은 두 지표가 모두 증가했습니다.

### 2.3 Before vs After: 전역 `synchronized` 락 → 64비트 CAS 상태 워드

여러 HTTP 스레드가 동시에 `begin()`과 `record()`를 호출하는 순간에 종료(`close()` → `seal()`)도 들어올 수 있습니다. 두 버전의 실제 코드를 나란히 비교하면 차이가 확연히 드러납니다.

#### Before · Slice 1 초안 (`synchronized (gate)` + `LinkedHashMap`)

```java
// Slice 1 초안 (4fb099f)
Observation begin() {
    synchronized (gate) { // 모든 스레드가 진입마다 전역 락 대기
        if (!accepting) {
            return null;
        }
        active++;
    }
    long threadId = Thread.currentThread().threadId();
    Long requestId = context.requestId();
    Long transactionId = context.transactionId();
    return new Observation(now(), threadId, requestId, transactionId);
}

void record(Observation call, long end, String type, Map<String, Object> attributes,
            Throwable failure, int leaseDelta) {
    if (call == null) {
        return;
    }
    Map<String, Object> event = event(type, call.start(), end); // 매번 LinkedHashMap 할당
    // ... attributes put ...
    synchronized (gate) { // 락 안에서 또 queue.offer()의 내부 ReentrantLock 획득
        active--;
        if (!accepting) {
            return;
        }
        observed++;
        openLeases += leaseDelta;
        if (!queue.offer(event)) {
            dropped++;
        }
    }
}
```

#### After · Phase 1 (`64-bit AtomicLong` 비트 패킹 CAS + `publishing` 보호막)

```text
state (64-bit AtomicLong)
┌───┬───────────────────────────────────────────────────────────────┐
│ 1 │                     63 bits: active count                     │
└───┴───────────────────────────────────────────────────────────────┘
 bit 63: ACCEPTING_BIT (1 = 접수 중, 0 = 종료/sealed)
```

실제 구현([CaptureSession.java](../../capture/src/main/java/io/github/guseoh/scree/capture/CaptureSession.java))입니다.

```java
private static final long ACCEPTING_BIT = 1L << 63;

Observation begin() {
    while (true) {
        long current = state.get();
        if ((current & ACCEPTING_BIT) == 0L) {
            return null;
        }
        if (state.compareAndSet(current, current + 1L)) {
            break;
        }
    }
    long threadId = Thread.currentThread().threadId();
    Long requestId = context.requestId();
    Long transactionId = context.transactionId();
    return new Observation(now(), threadId, requestId, transactionId);
}

void record(Observation call, ScreeEvent event, int leaseDelta) {
    if (call == null) {
        return;
    }
    if ((state.get() & ACCEPTING_BIT) == 0L) {
        state.decrementAndGet();
        return;
    }
    publishing.incrementAndGet(); // Writer가 CAPTURE_END를 먼저 쓰지 못하게 막는 짧은 보호막
    try {
        if ((state.get() & ACCEPTING_BIT) == 0L) {
            return;
        }
        observed.incrementAndGet();
        if (leaseDelta != 0) {
            openLeases.addAndGet(leaseDelta);
        }
        if (!queue.offer(event)) {
            dropped.incrementAndGet();
        }
    } finally {
        publishing.decrementAndGet();
        state.decrementAndGet();
    }
}

private void seal() {
    while (true) {
        long current = state.get();
        if ((current & ACCEPTING_BIT) == 0L) {
            return;
        }
        long next = current & ~ACCEPTING_BIT;
        if (state.compareAndSet(current, next)) {
            sealedAt.compareAndSet(-1L, now());
            sealedInFlight.compareAndSet(-1L, next); // 종료 순간 진행 중이던 호출 수 고정
            return;
        }
    }
}
```

#### 왜 `active == 0`이 아니라 `publishing == 0`을 기다리는가?

```mermaid
sequenceDiagram
  participant Slow as "HTTP Thread A (Slow SQL)"
  participant Fast as "HTTP Thread B (Publishing)"
  participant Stop as "stop() / seal()"
  participant Writer as "scree-jsonl Writer"

  Slow->>Slow: begin() -> active=1, publishing=0
  Note over Slow: 느린 JDBC 호출 중 (10초 대기)
  Fast->>Fast: begin() -> active=2, publishing=0
  Fast->>Fast: publishing.incrementAndGet() -> publishing=1
  Stop->>Stop: seal() -> ACCEPTING_BIT=0, sealedInFlight=2
  Writer->>Writer: publishing==1 확인 -> 잠깐 대기 (수 마이크로초)
  Fast->>Fast: observed++, queue.offer(event)
  Fast->>Fast: publishing.decrementAndGet() -> publishing=0
  Note over Writer: Slow(active=1)는 안 기다림!
  Writer->>Writer: queue drain 완료 -> CAPTURE_END 기록 (inFlight=2, INCOMPLETE)
```

이 패턴의 핵심은 **구분**입니다. `active`에는 "느린 JDBC 호출 중인 스레드"가 포함되므로 종료 시 이를 기다리면 캡처 중지가 영원히 멈출 수 있습니다. 반면 `publishing` 안에는 **비블로킹 메모리 연산 3개(`observed`, `openLeases`, `queue.offer`)**만 있으므로 Writer는 단 몇 마이크로초만 기다리면 `observed == written + dropped + unwritten` 불변식을 완벽하게 지킨 채 `CAPTURE_END`를 쓸 수 있습니다.

### 2.4 배치 flush: 실시간 Tail 반응성과 I/O 효율의 균형

| flush 전략 | 초당 10,000건 시 `flush()` 횟수 | 부하 적을 때 Tail 지연 | 평가 |
| --- | --- | --- | --- |
| 매 이벤트마다 `flush()` | 10,000회 | ~0ms | 디스크 시스템 콜 오버헤드 과다 |
| 종료 시 1회만 `flush()` | 1회 | 캡처 종료 전까지 전체 미노출 | Phase 2 실시간 스트리밍 불가 |
| **`150ms` 또는 `256건` 배치** | **약 40회** | **최대 `150ms`** | **채택 (반응성 + I/O 균형)** |

실제 구현([CaptureSession.java](../../capture/src/main/java/io/github/guseoh/scree/capture/CaptureSession.java))의 Writer 루프입니다.

```java
while (true) {
    boolean accepting = (state.get() & ACCEPTING_BIT) != 0L;
    if (!accepting && publishing.get() == 0L && queue.isEmpty()) {
        break;
    }
    long pollMs = accepting ? Math.min(25L, Math.max(1L, config.flushInterval().toMillis())) : 5L;
    ScreeEvent first = queue.poll(pollMs, TimeUnit.MILLISECONDS);
    if (first != null) {
        batch.add(first);
        if (batchSize > 1) {
            queue.drainTo(batch, batchSize - 1); // 최대 256건 한꺼번에 회수
        }
        for (ScreeEvent event : batch) {
            json.writeLine(output, event);
        }
        written.addAndGet(batch.size());
        boolean reachedBatch = batch.size() >= batchSize;
        batch.clear();
        long elapsed = System.nanoTime() - lastFlush;
        if (reachedBatch || elapsed >= flushIntervalNanos || (state.get() & ACCEPTING_BIT) == 0L) {
            output.flush();
            lastFlush = System.nanoTime();
        }
    } else if (System.nanoTime() - lastFlush >= flushIntervalNanos) {
        output.flush();
        lastFlush = System.nanoTime();
    }
}
```

### 2.5 SQL 정규화(Fingerprint): 보안과 진단을 동시에 지키는 스캐너

단순 정규식으로 SQL을 마스킹하면 `'hello -- world'` 같은 문자열 내부의 주석, `'it''s 123'` 같은 이스케이프 따옴표, `orders_2026` 같은 식별자 숫자를 망가뜨립니다. [SqlNormalizer.java](../../core/src/main/java/io/github/guseoh/scree/core/sql/SqlNormalizer.java)는 문자 단위 스캐너로 이를 정확히 처리합니다.

```java
public static Optional<NormalizedSql> normalize(String rawSql, SqlFingerprintMode mode) {
    if (mode == null || mode == SqlFingerprintMode.OFF || rawSql == null || rawSql.isBlank()) {
        return Optional.empty();
    }
    String stripped = stripCommentsAndLiterals(rawSql);
    String collapsedIn = IN_LIST_PATTERN.matcher(stripped).replaceAll("IN (?)");
    String normalized = collapseWhitespace(collapsedIn);
    if (normalized.isEmpty()) {
        return Optional.empty();
    }
    SqlKind kind = classify(normalized);
    // 512자 절단 전 전체 정규화 문자열로 해시해 긴 쿼리 충돌을 방지한다.
    String fingerprint = sha256Prefix16(normalized);
    String template = mode == SqlFingerprintMode.HASH_ONLY ? null : truncate(normalized);
    return Optional.of(new NormalizedSql(fingerprint, template, kind));
}
```

`stripCommentsAndLiterals()`의 핵심 분기입니다.

```java
// 단일 따옴표 문자열 리터럴: '' 및 \' 이스케이프 처리
if (c == '\'') {
    out.append('?');
    i++;
    while (i < len) {
        char s = sql.charAt(i);
        if (s == '\\' && i + 1 < len) {
            i += 2;
        } else if (s == '\'') {
            if (i + 1 < len && sql.charAt(i + 1) == '\'') {
                i += 2;
            } else {
                i++;
                break;
            }
        } else {
            i++;
        }
    }
    continue;
}
// 식별자 내부 숫자(col1, orders_2026)는 보존하고 독립 숫자 리터럴(정수/실수/16진수)만 치환
if (isDigit(c) && (i == 0 || !isIdentPart(sql.charAt(i - 1)))) {
    out.append('?');
    // ... 0x... / digits / decimal skip ...
    continue;
}
```

#### 입력 SQL → 모드별 출력 비교

입력: `SELECT col1 FROM orders_2026 WHERE email = 'secret@a.com' AND order_id IN (1, 2, 3) -- user note`

| 모드 | `sqlFingerprint` | `sqlKind` | `sqlTemplate` |
| --- | --- | --- | --- |
| `NORMALIZED` *(기본)* | 16자 hex (예: `a9f3c210e4b8120d`) | `SELECT` | `SELECT col1 FROM orders_2026 WHERE email = ? AND order_id IN (?)` |
| `HASH_ONLY` | 동일 16자 hex | `SELECT` | *(생략 / `null`)* |
| `OFF` | *(생략)* | *(생략)* | *(생략)* |

#### 실제 JSONL 이벤트 비교 (스키마 v1 vs v2 `JDBC_EXECUTE`)

```json
// v1 (Slice 1): 어떤 SQL이 실행됐는지 구분 불가
{"schemaVersion":1,"type":"JDBC_EXECUTE","leaseId":2,"jdbcMethod":"executeQuery","outcome":"SUCCESS"}

// v2 (Phase 1, NORMALIZED): 민감 파라미터는 없고 패턴·종류·해시만 포함
{"schemaVersion":2,"type":"JDBC_EXECUTE","leaseId":2,"jdbcMethod":"executeQuery","sqlFingerprint":"...","sqlTemplate":"SELECT entry_value FROM entries WHERE id = ?","sqlKind":"SELECT","outcome":"SUCCESS"}
```

---

## 3. 설계 선택과 트레이드오프

### 3.1 순수 Java `core` 모듈 분리 vs `capture` 내부 배치

`ScreeEvent` sealed interface와 12개 `record`, `SqlNormalizer`를 별도 `core` 모듈로 분리하면 Gradle 모듈이 하나 늘어납니다. 대신 `core`는 **Spring, JDBC, Jackson 등 외부 런타임 의존성이 0**입니다. 덕분에 Phase 2의 `scree-analyzer`와 `scree-server`가 `capture`의 Servlet/Connector/J 의존성을 전혀 끌어오지 않고도 컴파일 타임 타입 안전성으로 동일한 이벤트를 공유할 수 있습니다.

### 3.2 `PreparedStatement` 시점 1회 정규화 vs `execute`마다 정규화

[JdbcLease.java](../../capture/src/main/java/io/github/guseoh/scree/capture/JdbcLease.java)는 `prepareStatement(sql)`/`prepareCall(sql)` 반환 직후 `extractNormalizedSql(args)`를 **딱 1회**만 호출하고, 원문 SQL 문자열은 버린 채 가벼운 `NormalizedSql` 객체만 Statement 프록시에 보관합니다.

```java
if (result instanceof Statement statement && ("createStatement".equals(api)
        || "prepareStatement".equals(api) || "prepareCall".equals(api))) {
    NormalizedSql preparedSql = extractNormalizedSql(args); // 1회만 정규화, 원문 미보관
    return wrapStatement(statement, (Connection) proxy, preparedSql);
}
```

같은 `PreparedStatement`를 루프에서 100번 실행해도 SHA-256 비용이 1번만 들고, 원문 SQL이 메모리에 남지 않습니다.

### 3.3 동적 `CaptureController` 상태 머신 & 세션별 `CaptureContext` 격리

```mermaid
stateDiagram-v2
  [*] --> IDLE
  IDLE --> STARTING : "start(config)"
  STARTING --> CAPTURING : "events.jsonl opened"
  STARTING --> FAILED : "IO error"
  CAPTURING --> DRAINING : "stop() / duration timer"
  DRAINING --> IDLE : "drain done & meta.json saved"
  FAILED --> IDLE : "next start()"
```

`ThreadLocal<State>`(`CaptureContext`)를 컨트롤러 전역이 아니라 **각 `CaptureSession` 내부**에 두었기 때문에, `sessionA`에서 `sessionB`로 전환되는 순간 진행 중인 요청이 겹쳐도 `sessionA`의 `finally`가 `sessionA.context`만 정리합니다. 또한 `IDLE` 상태에서는 `controller.current()`가 volatile read 1회로 `null`을 반환해 평상시 오버헤드를 사실상 0으로 유지합니다.

### 3.4 `@RestController` 대신 `CaptureControlFilter` + 3중 보안 가드

대상 앱에 `@RestController`를 추가하면 MVC 매핑·인터셉터·메시지 컨버터 설정과 충돌할 여지가 생깁니다. [CaptureControlFilter.java](../../capture/src/main/java/io/github/guseoh/scree/capture/CaptureControlFilter.java)는 Servlet 필터 계층에서 제어 경로만 가로채고 나머지 요청은 즉시 `chain.doFilter`로 넘깁니다.

```java
@Override
protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
    String path = request.getRequestURI();
    if (!enabled || !matchesBasePath(path)) { // 가드 1: 기본 비활성
        chain.doFilter(request, response);
        return;
    }
    if (prodProfileActive && !allowInProd) { // 가드 2: prod/production 프로필 차단
        writeError(response, HttpServletResponse.SC_FORBIDDEN,
                "CONTROL_DISABLED_IN_PROD", "Scree control endpoint is disabled when a production profile is active.");
        return;
    }
    if (!isLoopback(request.getRemoteAddr())) { // 가드 3: 루프백(127.0.0.1 / ::1) 외 차단
        writeError(response, HttpServletResponse.SC_FORBIDDEN,
                "LOCALHOST_ONLY", "Scree control endpoint accepts loopback requests only.");
        return;
    }
    // ... GET /status, POST /captures/start, POST /captures/stop ...
}
```

---

## 4. 실제 구현 구조와 실행 흐름

### 추가/변경된 핵심 파일 지도

| 모듈 | 파일 | 역할 |
| --- | --- | --- |
| `core` | `ScreeEvent.java` + 12개 `*Event.java` | 스키마 v2 sealed `record` 계층, `SafeError`, `SqlFingerprintMode`, `SqlKind`, `NormalizedSql` |
| `core` | `SqlNormalizer.java` | 주석·문자열·숫자 마스킹, `IN (?)` 축약, SHA-256 16자 해시, 모드별 출력 |
| `capture` | `CaptureConfig.java` | 불변 캡처 설정(배치 주기/크기, 큐 용량, SQL 모드, 풀 메타) |
| `capture` | `ScreeEventJson.java` | Jackson 3(`tools.jackson.*`) 기반 `NON_NULL` JSONL 직렬화 |
| `capture` | `CaptureSession.java` | Lock-Free CAS 상태 워드, `publishing` 보호막, 배치 flush JSONL Writer, `meta.json` 원자적 저장 |
| `capture` | `JdbcLease.java` | `prepareStatement` 시 1회 정규화, v2 이벤트 발행, `unwrap`/`getConnection`/`close` 계약 보존 |
| `capture` | `CaptureController.java` | `IDLE ↔ CAPTURING ↔ DRAINING` 상태 머신, `AtomicReference<CaptureSession>`, 자동 종료 타이머 |
| `capture` | `CaptureControlFilter.java` | `/internal/scree/{status,captures/start,captures/stop}` + 3중 보안 가드 |
| `capture` | `InstrumentedDataSource.java`, `CaptureRequestFilter.java`, `CaptureTransactionListener.java` | 동적 `Supplier<CaptureSession>` 지원 + `managerType`(`JDBC`/`JPA`) 기록 |
| `testbed` | `TestbedConfiguration.java`, `TestbedMysqlTest.java` | HikariCP MXBean 연동, 정적/동적 모드 모두 지원, 실제 MySQL 8.4.9 검증 |

### 동적 캡처 한 사이클 시퀀스

```mermaid
sequenceDiagram
  autonumber
  participant UI as "Client / scree-server"
  participant Ctrl as "CaptureControlFilter -> CaptureController"
  participant App as "CaptureRequestFilter / JdbcLease"
  participant Writer as "CaptureSession Writer"
  participant FS as "events.jsonl & meta.json"

  UI->>Ctrl: POST /internal/scree/captures/start
  Ctrl->>Writer: open(events.jsonl, CaptureConfig)
  Ctrl-->>UI: 202 Accepted (captureId, state=CAPTURING)
  App->>App: controller.current() != null -> 계측 & 1회 SQL 정규화
  App->>Writer: Lock-Free CAS + queue.offer(ScreeEvent)
  Writer->>FS: 150ms 또는 256건 배치 flush
  UI->>Ctrl: POST /internal/scree/captures/stop
  Ctrl->>Ctrl: active.set(null) (후속 요청 오버헤드 0 복귀)
  Ctrl->>Writer: seal() -> publishing==0 & drain -> CAPTURE_END + meta.json
  Ctrl-->>UI: 200 OK (COMPLETE, summary)
```

---

## 5. 검증 결과 및 시행착오·개선 기록

### 잡은 버그 1 · 제어 요청 자기 관측(`inFlight == 1` → `INCOMPLETE`) 예방
`CaptureRequestFilter`가 `/internal/scree/captures/stop` 요청 자체를 감싸면, `stop()` 내부 `seal()` 시점에 필터 자신의 `begin()`이 아직 끝나지 않아 **모든 동적 캡처가 `inFlight == 1` → `INCOMPLETE`**로 판정됩니다. [CaptureRequestFilter.java](../../capture/src/main/java/io/github/guseoh/scree/capture/CaptureRequestFilter.java)에서 `shouldNotFilter()`를 오버라이드해 제어 경로 접두사를 제외했습니다.

```java
@Override
protected boolean shouldNotFilter(HttpServletRequest request) {
    String path = request.getRequestURI();
    return path != null && (path.equals(excludedPrefix) || path.startsWith(excludedPrefix + "/"));
}
```

### 잡은 버그 2 · `CaptureControllerTest`의 `DRAINING → IDLE` 대기 레이스
`CaptureController.stop()`은 먼저 `active.set(null)`을 실행한 뒤 `session.close()`(배치 드레인 + `meta.json` 저장)를 완료하고 나서야 `lastCompleted`와 `state = IDLE`을 갱신합니다. 단위 테스트가 `controller.current() == null`만 보고 빠져나오면 `DRAINING` 중인 짧은 틈에 `lastCompleted == null`을 읽어 실패했습니다.

```java
// 수정 전: active가 null이 되자마자 DRAINING 중에 빠져나옴
while (controller.current() != null && System.currentTimeMillis() < deadline) {
    Thread.sleep(50);
}

// 수정 후: IDLE 복귀(= drain 및 lastCompleted 갱신 완료)까지 대기
while ((controller.current() != null || !"IDLE".equals(controller.status().state()))
        && System.currentTimeMillis() < deadline) {
    Thread.sleep(50);
}
```

### 기타 수정 및 계약 점검
- **기존 Slice 1 테스트 계약 갱신**: SQL을 완전히 제외했던 v1과 달리 v2 `NORMALIZED` 모드에서는 정규화 템플릿을 기록하므로, `TestbedMysqlTest`에서 민감 리터럴/비밀번호/URI 부재 검증은 그대로 유지하고 정규화 템플릿·해시 존재 검증으로 갱신했습니다. `HASH_ONLY` 모드에서 `sqlTemplate`이 완전히 빠지는 것도 실제 MySQL 통합 테스트로 확인했습니다.
- **Jackson 3 패키지 호환성**: Spring Boot 4.1.0은 `tools.jackson.databind.json.JsonMapper`를 쓰되 `@JsonInclude`는 여전히 `com.fasterxml.jackson.annotation.JsonInclude`를 사용합니다.
- **최종 검증 결과** ([results/phase-01.md](../../results/phase-01.md)):
  - 로컬 Windows: `.\gradlew.bat --no-daemon build :testbed:compileIntegrationTestJava` → `BUILD SUCCESSFUL` (`:core:test` 5건, `:capture:test` 10건, 통합 테스트 컴파일 통과)
  - GitHub Actions: [CI 51688152806](https://github.com/guseoh/Scree/actions/runs/51688152806) — `ubuntu-latest`(실제 MySQL 8.4.9 `:testbed:integrationTest` 5건, 1m19s) · `windows-latest`(1m12s) 모두 통과

---

## 6. 기술 블로그 추천 주제 & 글 구성 초안

### 주제 1. *"Java 프로파일러에서 `synchronized`를 지우는 법 — 64비트 CAS 상태 워드와 2단계 `publishing` 패턴"*
- **핵심 메시지**: 단순히 `synchronized`를 `AtomicLong`으로 바꾸면 종료(`seal`)와 큐 적재(`offer`) 사이에 미묘한 유실 레이스가 생긴다. 비트 패킹 + 짧은 `publishing` 보호막으로 느린 JDBC 호출을 기다리지 않으면서 정확한 카운터를 지키는 방법을 다룬다.
- **블로그에 바로 넣을 자료**: 2.3절 Before/After 코드 비교 + `ACCEPTING_BIT` 레이아웃 그림 + `publishing` 시퀀스 다이어그램 + `CaptureSessionConcurrencyTest`(16스레드 × 200건) 결과.
- **권장 목차**:
  1. 왜 프로파일러 안의 `synchronized`가 부하 테스트를 망치는가?
  2. 64비트 `AtomicLong`에 `accepting` 비트와 `active` 카운트를 함께 담기
  3. 종료 레이스의 함정: `active == 0`을 기다리면 안 되는 이유와 `publishing` 카운터
  4. 16스레드 동시 스트레스 테스트로 증명하는 불변식 (`observed == written + dropped + unwritten`)

### 주제 2. *"SQL 원문은 빼고 N+1은 잡고 싶다 — 문자 스캐너 기반 `SqlNormalizer` 설계기"*
- **핵심 메시지**: 정규식 몇 줄로 SQL을 마스킹하면 이스케이프 따옴표, 주석, `orders_2026` 같은 식별자 숫자, 가변 `IN (...)` 목록에서 바로 구멍이 생긴다. 안전하고 결정적인 SQL Fingerprint 생성 원리와 3단계 보안 모드를 소개한다.
- **블로그에 바로 넣을 자료**: 2.5절 `stripCommentsAndLiterals()` 코드 + 입력 SQL → 모드별 출력 비교표 + v1 vs v2 JSONL 비교 예시.
- **권장 목차**:
  1. 왜 `executeQuery`만으로는 부족하고, 원문 SQL은 위험한가?
  2. 정규식 대신 문자 단위 상태 머신이 필요한 4가지 엣지 케이스
  3. `IN (1, 2)`와 `IN (1, 2, 3, 4)`를 같은 해시로 묶는 법과 512자 절단 순서
  4. `PreparedStatement` 시점 1회 정규화로 런타임 오버헤드 줄이기

### 주제 3. *"앱 재시작 없이 피크 구간만 캡처하기 — Spring Boot `Filter` 기반 동적 프로파일링 제어와 안전 가드"*
- **핵심 메시지**: 부하 테스트 워밍업 노이즈를 피하려면 동적 Start/Stop이 필요하다. 대상 앱의 MVC 구성을 건드리지 않고 Servlet 필터와 `AtomicReference<CaptureSession>`으로 제어기를 붙이면서, 실수로 운영에 노출되지 않도록 3중 가드를 설계하고 자기 관측(`inFlight == 1`) 버그를 해결한 과정을 공유한다.
- **블로그에 바로 넣을 자료**: 3.3절 상태 전이 다이어그램 + 3.4절 `CaptureControlFilter` 3중 가드 코드 + 5절 `shouldNotFilter()` 자기 관측 해결 사례.
- **권장 목차**:
  1. 단일 고정 세션 캡처의 불편함과 `IDLE` 오버헤드 0 설계
  2. 세션별 `CaptureContext` 격리로 다회 캡처 간 `ThreadLocal` 누수 차단하기
  3. `@RestController` 대신 `OncePerRequestFilter`를 선택한 이유와 자기 관측 함정
  4. 로컬 제어 API 3중 안전 가드 (기본 비활성 / 루프백 전용 / `prod` 프로필 차단)
