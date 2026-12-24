# Phase 1 해설 · JDBC 계측, Lock-Free 버퍼, SQL 정규화와 동적 캡처 제어

Phase 0에서 전체 아키텍처와 설계 계약을 확정했다면, Phase 1은 그 설계를 **대상 Spring Boot JVM 안에서 실제로 돌아가는 수집기(`scree-core` + `scree-capture`)**로 옮기는 단계입니다. 이 글에서는 단순한 기능 목록이 아니라, 왜 전역 `synchronized` 락을 걷어냈는지, 64비트 CAS 상태 워드는 어떻게 레이스 없이 동작하는지, SQL 정규화는 어떤 함정을 피해야 하는지, 그리고 동적 Start/Stop 제어 API에 왜 안전 가드를 걸었는지를 차근차근 설명합니다.

---

## 1. 이 단계에서 해결하려는 문제

PR #2로 병합된 초기 Slice 1 구현은 *"실제 HikariCP와 MySQL 8.4.9 위에서 요청·트랜잭션·Lease·반납을 연결해 JSONL로 남긴다"*는 핵심 가설을 증명했습니다. 하지만 Phase 0에서 확정한 확대 MVP(실시간 스트리밍 + 웹 UI + SQL/N+1 분석 + 다회 캡처)로 넘어가기 전에, Slice 1 초안에는 **네 가지 구조적 한계**가 남아 있었습니다.

1. **관측자 효과(Observer Effect) 위험이 있는 전역 락**: 초기 `CaptureSession`은 모든 `begin()`과 `record()` 호출마다 단일 `synchronized (gate)` 락을 두 번씩 획득했고, 그 안에서 `ArrayBlockingQueue.offer()`(내부 `ReentrantLock`)를 또 호출했습니다. 이벤트도 매번 `LinkedHashMap<String, Object>`를 할당해 직렬화했습니다. 동시 요청이 몰리는 부하 테스트에서 프로파일러 자신이 병목이 될 수 있는 구조였습니다.
2. **스키마 계약의 부재**: `Map<String, Object>` 기반 스키마 v1은 컴파일 타임 검증이 없고 `capture` 모듈 안에 갇혀 있어, 이후 `scree-analyzer`와 `scree-server`가 공유하기 어려웠습니다.
3. **SQL 패턴 식별 불가**: `jdbcMethod`(`executeQuery`)만으로는 어떤 쿼리가 느린지, 같은 쿼리가 N+1로 수십 번 반복되는지 전혀 알 수 없었습니다.
4. **앱 재시작에 묶인 단일 세션 생명주기**: 초기 `TestbedConfiguration`은 앱 시작 시 파일 하나를 열어두고 종료 시 닫았습니다. 부하 테스트의 워밍업을 빼고 피크 30초만 여러 번 캡처하려면 앱을 매번 껐다 켜야 했습니다.

Phase 1의 목표는 이 네 가지를 모두 해결해 **Phase 2(실시간 Tail + SQLite WAL + Analyzer)**와 **Phase 4(WebSocket + 웹 UI)**가 안심하고 올라설 수 있는 단단한 수집기 기반을 완성하는 것입니다.

---

## 2. 꼭 알아야 할 핵심 개념

### 2.1 JDBC 프록시 경계와 `unwrap` / `Statement.getConnection()`의 함정

Spring 애플리케이션이 `DataSource.getConnection()`을 호출하면 실제로는 HikariCP가 만든 `ProxyConnection`이 반환됩니다. Scree의 `InstrumentedDataSource`는 그 위에 한 겹 더 얇은 JDK 동적 프록시(`JdbcLease`)를 씌웁니다.

여기서 JDBC 래퍼를 직접 만들 때 반드시 지켜야 하는 계약이 세 가지 있습니다.

- **`equals`, `hashCode`, `toString`**: 동적 프록시에서 `Object` 메서드를 그대로 위임하면 `proxy.equals(proxy)`가 `false`가 되거나 컬렉션 키로 쓸 때 깨집니다. Scree는 프록시 자신의 아이덴티티(`proxy == args[0]`, `System.identityHashCode(proxy)`)로 처리합니다.
- **`Statement.getConnection()` 복귀 경로**: 많은 라이브러리(Spring, Hibernate 등)가 `statement.getConnection()`으로 원래 커넥션을 다시 꺼내 씁니다. 만약 이 호출이 내부 `delegate`(HikariCP 커넥션)를 그대로 돌려주면, 그 이후의 `commit()`이나 `close()`가 Scree 래퍼를 우회해 **Lease가 영원히 열린 상태(`openLeases > 0`)**로 남습니다. 그래서 `result == delegate`이면 반드시 바깥쪽 `applicationConnection` 프록시를 되돌려줘야 합니다.
- **`unwrap` / `isWrapperFor`와 예외 보존**: 호출자가 `JdbcConnection.class` 같은 벤더 인터페이스를 요구할 때 정상적으로 위임해야 하고, 리플렉션(`Method.invoke`)이 예외를 `InvocationTargetException`으로 감싸 던지는 것을 반드시 벗겨(`invocation.getCause()`) **원래 `SQLException` 타입·SQLState·vendorCode를 그대로 전파**해야 합니다.

### 2.2 무왕복 물리 세션 ID (`JdbcConnection.getId()`)

MySQL 락 테이블은 논리 `leaseId`가 아니라 물리 세션 ID(`CONNECTION_ID()`)만 알고 있습니다. 가장 쉬운 방법은 커넥션을 빌릴 때마다 `SELECT CONNECTION_ID()`를 날리는 것이지만, 부하 테스트 중 매 획득마다 DB 네트워크 왕복을 1회 추가하는 것은 명백한 관측자 효과입니다.

MySQL Connector/J는 TCP 연결 및 핸드셰이크를 맺을 때 이미 서버로부터 할당받은 연결 ID를 메모리에 보관하고 있습니다. `ConnectorJSessionId.read(raw)`는 `connection.unwrap(JdbcConnection.class).getId()`로 이 값을 메모리에서 그대로 읽어옵니다. 실제 MySQL 8.4.9 검증(Slice 1 PR #2)에서 `general_log` 명령 수와 `performance_schema.socket_summary_by_instance` 송수신 바이트 증가량이 모두 **0**임이 확인되었고(같은 연결에서 실행한 `SELECT 1` 양성 대조군은 두 지표가 모두 증가), Phase 1에서도 동일한 계약을 그대로 유지했습니다.

### 2.3 `synchronized` 전역 락 vs 64비트 CAS 상태 워드

여러 스레드가 동시에 캡처 세션에 진입(`begin()`)하고 이벤트를 기록(`record()`)하면서, 동시에 종료 요청(`close()` → `seal()`)도 들어올 수 있는 상황을 생각해 봅시다.

단순하게 `synchronized (gate)`를 쓰면 정확성은 쉽게 얻지만, **수백 개의 HTTP 스레드가 이벤트를 기록하려는 찰나마다 한 줄로 서야 하는 직렬화 병목**이 생깁니다. 게다가 그 안에서 `queue.offer()`까지 호출하면 락 안에 락을 중첩하는 셈이 됩니다.

Phase 1의 `CaptureSession`은 이를 **64비트 `AtomicLong state` 비트 패킹 + 2단계 `publishing` 카운터**로 해결했습니다.

```text
state (64-bit AtomicLong)
┌───┬───────────────────────────────────────────────────────────────┐
│ 1 │                     63 bits: active count                     │
└───┴───────────────────────────────────────────────────────────────┘
 bit 63: ACCEPTING_BIT (1 = 접수 중, 0 = 종료/sealed)
```

이 구조가 어떻게 레이스 없이 동작하는지 단계별로 보면 명쾌합니다.

1. **`begin()`**: CAS 루프로 `ACCEPTING_BIT`가 1인지 확인하고, 맞으면 `state`를 `current + 1`로 원자적 증가시킵니다. 이미 0이면(sealed) 즉시 `null`을 반환해 아무 작업도 하지 않습니다.
2. **`seal()`**: `close()`가 호출되면 CAS 루프로 `ACCEPTING_BIT`만 0으로 끄고, 바로 그 순간의 `active` 개수를 `sealedInFlight`에 고정 기록합니다. 만약 어떤 스레드가 느린 JDBC 호출 도중이었다면 그 개수가 정확히 `inFlight`로 남아 `INCOMPLETE` 근거가 됩니다.
3. **`record()`의 `publishing` 보호막**:
   - 만약 스레드 A가 `ACCEPTING_BIT == 1`을 보고 `observed`를 올리기 **직전**에 `seal()`이 실행되면, Writer 스레드가 아직 큐에 들어오지도 않은 이벤트를 놓치고 `CAPTURE_END`를 먼저 써버릴 수 있습니다.
   - 이를 막기 위해 `record()`는 `publishing.incrementAndGet()`을 올린 뒤 `ACCEPTING_BIT`를 한 번 더 확인하고, **비블로킹 메모리 연산 3개(`observed`, `openLeases`, `queue.offer`)**만 수행한 뒤 `publishing`과 `active`를 내립니다.
   - Writer 스레드는 `ACCEPTING_BIT == 0` **AND** `publishing.get() == 0` **AND** `queue.isEmpty()`가 모두 참일 때만 `CAPTURE_END`를 씁니다.
   - 중요한 점: 느린 JDBC 호출 중인 스레드는 `active`는 1이지만 `publishing`은 0입니다. 그래서 Writer는 느린 JDBC 호출을 영원히 기다리지 않으면서도, 이미 큐에 넣는 중인 이벤트는 단 한 건도 유실하지 않고 정확한 카운터(`observed == written + dropped + unwritten`)를 보장합니다.

### 2.4 배치 flush가 파일 Tail 스트리밍에 주는 의미

Target JVM의 백그라운드 Writer가 이벤트마다 `output.flush()`를 부르면 디스크 시스템 콜 비용이 커지고, 반대로 버퍼가 가득 찰 때까지 아예 flush를 안 하면 `scree-server`의 실시간 `JsonlTailIngester`가 몇 초 동안 새 이벤트를 못 보게 됩니다.

Phase 1에서는 **시간 기준(기본 `150ms`) 또는 건수 기준(기본 `256건`)** 중 먼저 도달하는 쪽에서 `queue.drainTo(batch, 255)`로 한꺼번에 꺼내 쓰고 flush합니다.
- 부하가 적을 때도 최대 150ms 안에는 디스크에 노출되어 실시간 대시보드 반응성이 유지됩니다.
- 부하가 폭주할 때도 256건 단위로 묶어 쓰므로 I/O 호출 수가 수백 분의 1로 줄어듭니다.

### 2.5 SQL 정규화(Fingerprint)의 보안과 정확성 균형

`SqlNormalizer`는 원시 SQL과 바인딩 값을 캡처에 남기지 않으면서도 *"같은 패턴의 쿼리가 몇 번 반복되었는가"*를 알아내기 위한 순수 Java 상태 머신입니다. 단순 정규식 치환 대신 문자 단위 스캐너를 쓴 이유는 엣지 케이스 때문입니다.

- **문자열 안의 주석이나 숫자**: `'hello -- world'`나 `'it''s 123'` 같은 문자열 내부를 정규식으로 건드리면 구문이 깨집니다. 문자 스캐너는 단일 따옴표 리터럴의 시작부터 `''`와 `\'` 이스케이프까지 정확히 건너뛰고 전체를 `?` 하나로 치환합니다.
- **식별자 안의 숫자 보존**: `SELECT col1 FROM orders_2026 WHERE id = 42`에서 `42`만 `?`로 바꾸고 `col1`, `orders_2026`의 숫자는 앞 문자가 식별자 문자(`isIdentPart`)인지 검사해 보존합니다.
- **`IN (...)` 가변 목록 축약**: `WHERE order_id IN (1, 2)`와 `WHERE order_id IN (10, 20, 30, 40)`은 사실상 같은 쿼리 패턴입니다. 리터럴 치환 후 `IN (?, ?, ...)`를 `IN (?)`로 합쳐 같은 `sqlFingerprint`(SHA-256 앞 16자 hex)로 묶습니다.
- **해시 계산 순서**: 템플릿이 512자를 넘겨 잘리더라도 **자르기 전 전체 정규화 문자열**로 해시를 계산하므로, 앞부분이 똑같은 두 긴 쿼리가 잘못 합쳐지지 않습니다.
- **3단계 보안 모드**: 기본 `NORMALIZED`(템플릿+해시), 민감 식별자 우려 시 `HASH_ONLY`(해시+종류만, 템플릿 생략), 완전 비활성 `OFF`를 지원합니다.

---

## 3. 설계 선택과 트레이드오프

### 3.1 순수 Java `core` 모듈 분리 vs `capture` 내부 배치

`ScreeEvent` sealed interface와 12개 `record`, `SqlNormalizer`를 별도 `core` 모듈로 분리하면 Gradle 모듈이 하나 늘어납니다. 하지만 `core`는 **Spring, JDBC, Jackson 등 외부 런타임 의존성이 0**입니다. 덕분에 Phase 2의 `scree-analyzer`와 `scree-server`가 `capture`의 Servlet/Connector/J 의존성을 전혀 끌어오지 않고도 동일한 이벤트 계약을 컴파일 타임 타입 안전성으로 공유할 수 있습니다.

### 3.2 `PreparedStatement` 정규화 시점: `prepareStatement` 시 1회 vs `execute`마다

`JdbcLease`는 `prepareStatement(sql)` 또는 `prepareCall(sql)` 시점에 `SqlNormalizer.normalize()`를 **딱 1회**만 수행하고, 원문 SQL 문자열은 버린 채 가벼운 `NormalizedSql(fingerprint, template, kind)` 불변 객체만 Statement 프록시에 보관합니다.
- **장점**: 같은 `PreparedStatement`를 루프에서 100번 실행해도 정규화/SHA-256 비용이 1번만 들고, 원문 SQL이 메모리에 오래 남지 않습니다.
- **예외 경로**: `Statement.executeQuery(sql)`처럼 SQL을 실행 시점에 바로 넘기는 호출은 그때 즉시 정규화합니다.

### 3.3 동적 `CaptureController`의 세션별 `CaptureContext` 소유

`CaptureController`를 도입할 때, `ThreadLocal<State>`(`CaptureContext`)를 컨트롤러 전역에 둘지 각 `CaptureSession` 안에 둘지 선택해야 했습니다. Phase 1에서는 **각 `CaptureSession`이 자기 `CaptureContext`를 소유**하도록 유지했습니다.
- 캡처가 `IDLE`에서 `CAPTURING`으로, 또는 `sessionA`에서 `sessionB`로 바뀌는 순간 진행 중인 요청이 섞여도, `sessionA`의 `finally` 블록은 `sessionA.context`만 정리하므로 다음 캡처 `sessionB`로 `requestId`나 `transactionId`가 누수될 가능성이 0입니다.
- `IDLE` 상태에서는 `active.get()`(volatile read 1회)이 `null`을 반환해 `InstrumentedDataSource`, `CaptureRequestFilter`, `CaptureTransactionListener`가 즉시 원본으로 위임합니다.

### 3.4 제어 API를 `@RestController` 대신 `CaptureControlFilter`로 구현한 이유

대상 Spring Boot 앱에 `@RestController`를 등록하면 대상 앱의 `RequestMappingHandlerMapping`, Spring MVC 직렬화 설정, 인터셉터, 혹은 `spring.mvc` 경로 설정과 충돌할 여지가 생깁니다. `CaptureControlFilter`는 Servlet 필터 계층에서 `/internal/scree/*` 경로만 조용히 처리하고 나머지 요청은 즉시 `chain.doFilter`로 넘기므로 대상 앱의 MVC 구성을 전혀 오염시키지 않습니다.

또한 **기본 비활성(`enabled=false`) + 루프백(`127.0.0.1`, `::1`) 외 `403 LOCALHOST_ONLY` + `prod`/`production` 프로필 감지 시 `403 CONTROL_DISABLED_IN_PROD`**라는 3중 안전 가드를 걸어, 실수로 운영 환경에 올라가더라도 외부에서 캡처를 켜고 끌 수 없도록 막았습니다.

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

### 동적 캡처 한 사이클의 호출 흐름

```text
POST /internal/scree/captures/start
  → CaptureControlFilter (3중 보안 가드 통과 → JSON 파싱)
  → CaptureController.start() (lifecycleLock 하에 captureId 생성 → CaptureSession.open)
  → active.set(session), state = CAPTURING, (옵션) autoStopTask 예약
  → 202 Accepted { captureId, state, eventsPath }

GET /entries/1 (부하 테스트 중)
  → CaptureRequestFilter → controller.current() != null → session.context.enterRequest()
  → CaptureTransactionListener.beforeBegin() → managerType="JDBC"
  → InstrumentedDataSource.getConnection() → ConnectorJSessionId.read() (무왕복) → JdbcLease.wrap()
  → JdbcLease.prepareStatement() → SqlNormalizer.normalize() (1회만 계산, 원문 미보관)
  → PreparedStatement.executeQuery() → JdbcExecuteEvent(sqlFingerprint, sqlTemplate, sqlKind)
  → Background Writer (150ms 또는 256건) → events.jsonl flush()

POST /internal/scree/captures/stop
  → CaptureControlFilter → CaptureController.stop()
  → active.set(null) (즉시 후속 요청 오버헤드 0으로 복귀)
  → session.close() (seal → publishing==0 & queue empty 드레인 → CAPTURE_END + meta.json 원자적 기록)
  → 200 OK { captureId, state, completeness, summary }
```

---

## 5. 검증 결과 및 시행착오·개선 기록

- **기존 Slice 1 테스트 계약과의 충돌 점검**: 기존 `TestbedMysqlTest`는 `INSERT INTO`와 `SELECT entry_value`가 JSONL에 **없어야** 한다고 단언하고 있었습니다. 이는 SQL 식별을 완전히 뺐던 스키마 v1 기준입니다. Phase 1에서는 `NORMALIZED` 모드에서 리터럴/바인딩 값(`private-query`, `private-committed-value`, `private-rolled-back-value`, 비밀번호, `/entries/20`)은 여전히 **절대 포함되지 않음**을 단언하고, 정규화 템플릿(`SELECT entry_value FROM entries WHERE id = ?`)과 16자 해시는 정상 기록됨을 검증하도록 계약을 갱신했습니다. 동시에 `HASH_ONLY` 모드에서는 `sqlTemplate`이 완전히 생략되고 `sqlFingerprint`와 `sqlKind`만 남음을 실제 MySQL 통합 테스트(`dynamicControlApiRunsMultipleCapturesWithoutRestart`)에 추가했습니다.
- **제어 요청 자기 관측(`inFlight == 1`) 버그 예방**: `CaptureRequestFilter`가 `/internal/scree/captures/stop` 요청 자체를 감싸고 있으면, `stop()` 내부 `seal()` 시점에 필터 자신의 `begin()`이 아직 종료되지 않아 모든 동적 캡처가 `inFlight == 1` → `INCOMPLETE`로 판정됩니다. `CaptureRequestFilter.shouldNotFilter()`에서 제어 경로 접두사(기본 `/internal/scree`, 커스텀 `scree.control.base-path` 연동)를 제외해 해결했습니다.
- **Jackson 3 패키지 호환성**: Spring Boot 4.1.0은 Jackson 3(`tools.jackson.databind.json.JsonMapper`)을 기본 사용하되, `@JsonInclude` 어노테이션 패키지는 여전히 `com.fasterxml.jackson.annotation.JsonInclude`를 사용합니다. `ScreeEventJson`에서 `changeDefaultPropertyInclusion`으로 `NON_NULL`을 전역 설정해 모든 optional 필드를 깔끔하게 생략했습니다.
- **검증 증거**: 상세 빌드·단위 테스트 및 GitHub Actions Linux(MySQL 8.4.9 통합 포함)/Windows 결과는 [results/phase-01.md](../../results/phase-01.md)에 기록합니다. (로컬 Docker 미기동으로 실제 MySQL 검증은 PR CI에서 수행합니다.)

---

## 6. 기술 블로그 추천 주제 & 글 구성 초안

### 주제 1. *"Java 프로파일러에서 `synchronized`를 지우는 법 — 64비트 CAS 상태 워드와 2단계 `publishing` 패턴"*
- **핵심 메시지**: 단순히 `synchronized`를 `AtomicLong`으로 바꾸면 종료(`seal`)와 큐 적재(`offer`) 사이에 미묘한 유실 레이스가 생긴다. 비트 패킹 + 짧은 `publishing` 보호막으로 느린 JDBC 호출을 기다리지 않으면서 정확한 카운터를 지키는 방법을 다룬다.
- **권장 목차**:
  1. 왜 프로파일러 안의 `synchronized`가 부하 테스트를 망치는가?
  2. 64비트 `AtomicLong`에 `accepting` 비트와 `active` 카운트를 함께 담기
  3. 종료 레이스의 함정: `active == 0`을 기다리면 안 되는 이유와 `publishing` 카운터
  4. 16스레드 동시 스트레스 테스트로 증명하는 불변식 (`observed == written + dropped + unwritten`)

### 주제 2. *"SQL 원문은 빼고 N+1은 잡고 싶다 — 문자 스캐너 기반 `SqlNormalizer` 설계기"*
- **핵심 메시지**: 정규식 몇 줄로 SQL을 마스킹하면 이스케이프 따옴표, 주석, `orders_2026` 같은 식별자 숫자, 가변 `IN (...)` 목록에서 바로 구멍이 생긴다. 안전하고 결정적인 SQL Fingerprint 생성 원리와 3단계 보안 모드를 소개한다.
- **권장 목차**:
  1. 왜 `executeQuery`만으로는 부족하고, 원문 SQL은 위험한가?
  2. 정규식 대신 문자 단위 상태 머신이 필요한 4가지 엣지 케이스
  3. `IN (1, 2)`와 `IN (1, 2, 3, 4)`를 같은 해시로 묶는 법과 512자 절단 순서
  4. `PreparedStatement` 시점 1회 정규화로 런타임 오버헤드 줄이기

### 주제 3. *"앱 재시작 없이 피크 구간만 캡처하기 — Spring Boot `Filter` 기반 동적 프로파일링 제어와 안전 가드"*
- **핵심 메시지**: 부하 테스트 워밍업 노이즈를 피하려면 동적 Start/Stop이 필요하다. 대상 앱의 MVC 구성을 건드리지 않고 Servlet 필터와 `AtomicReference<CaptureSession>`으로 제어기를 붙이면서, 실수로 운영에 노출되지 않도록 3중 가드를 설계한 과정을 공유한다.
- **권장 목차**:
  1. 단일 고정 세션 캡처의 불편함과 `IDLE` 오버헤드 0 설계
  2. 세션별 `CaptureContext` 격리로 다회 캡처 간 `ThreadLocal` 누수 차단하기
  3. `@RestController` 대신 `OncePerRequestFilter`를 선택한 이유
  4. 로컬 제어 API 3중 안전 가드 (기본 비활성 / 루프백 전용 / `prod` 프로필 차단)
