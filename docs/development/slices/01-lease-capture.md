# Slice 1 · Connection Lease Capture

## 목표와 작업 범위

Spring Boot 기반 동기 Servlet Testbed에서 HikariCP와 MySQL 8.4를 사용해 요청의 JDBC 획득 시도부터 Lease 반납까지 기록한다. Testbed 설정에서 대상 DataSource, 요청 필터, JDBC 트랜잭션 매니저 Listener, 로컬 캡처 파일을 명시적으로 연결한다. 일반 도메인 코드 변경 없이 캡처를 켜고 끈다. Capture와 Testbed를 추가하며, 락 폴링, 시간 분석 엔진, CLI/Perfetto, 범용 Starter, 부하 테스트 자동화는 이후 범위다.

착수 시 [기준 스택 ADR](../../decisions/0001-baseline-stack.md)에 따라 실제 의존성을 해석한다. Spring Framework, HikariCP, Connector/J 및 MySQL 이미지의 실제 버전을 증거에 남긴다. JDBC 트랜잭션 매니저 한 종류를 우선 고정하고 그 구현을 기준으로 검증한다. 초기 정상 트랜잭션은 단순 동기 흐름이며 중첩·일시중단·재개를 관측하지 못하면 컨텍스트 연결을 미상으로 남긴다.

## 계측 및 컨텍스트

- [공통 JDBC 경계](../../architecture.md#jdbc-경계) 위에서 `getConnection()`과 사용자·암호를 받는 오버로드를 계측한다. 위임 직전과 위임 반환/예외 직후 시간을 잰다. 획득 타임아웃 등 실패에는 시도만 있고 Lease는 없다.
- `Connection` 래퍼가 Lease ID와 획득 시의 요청·트랜잭션 ID를 보존한다. 호출 시 컨텍스트가 다르거나 비어 있어도 래퍼의 Lease 연결은 유지한다. 호출 중 관측한 요청·트랜잭션과 획득 시 관측한 소유 관계를 교환하지 않는다.
- `Statement`·`PreparedStatement`·`CallableStatement`의 `execute*` 계열과 배치를 계측 후보에 포함한다. `prepareStatement`·`prepareCall`·`createStatement`와 `setAutoCommit` 등 명시적으로 선택한 API는 `JDBC_OTHER`로 기록한다. 값 바인딩이나 결과 읽기 전체는 초기 계측 범위에서 제외한다. 동일 위임 경계당 하나의 실행 구간을 기록하고 드라이버 내부 후속 작업은 외부 호출과 분리해 추정하지 않는다.
- 명시적 `commit()`과 `rollback()`을 각각 보존한다. Savepoint 롤백을 기록하면 호출 종류로 구분한다. 커넥션 반납 중 드라이버나 풀 내부의 암묵적 롤백은 `close()` 경계 안에 있다. `unwrap`, `isWrapperFor`, Statement의 `getConnection` 등 위임 의미와 우회 경로를 확인한다.
- Servlet 필터는 요청마다 새 ID를 만들고 `finally`에서 스코프를 정리한다. 동기 요청 중복 디스패치에서 중복 요청 이벤트를 피한다. 얻게 된 라우트 템플릿과 상태 코드만 저장하고 실제 URI와 요청 값은 제외한다.
- [TransactionExecutionListener](https://docs.spring.io/spring-framework/docs/7.0.x/javadoc-api/org/springframework/transaction/TransactionExecutionListener.html)의 before/after begin·commit·rollback을 관측한다. begin 전 새 ID를 준비하되, 각 콜백이 실제 JDBC 획득, commit/rollback, 자원 정리와 어떤 순서인지는 사용 버전의 소스와 실행으로 확인한다. 콜백에서 종료한 컨텍스트가 남아 있지 않은 경우에도 Lease 자체의 ID로 반납을 연결한다. begin 실패, 직접 JDBC 사용, 캡처 비활성화 시 원래 예외와 동작을 보존한다.
- 획득 성공 경계 이후 `unwrap(JdbcConnection.class)`과 Connector/J `getId()`를 후보로 사용한다. 원시 연결은 ID 조회 동안만 쓰며 추가 SQL이나 원시 연결에 대한 close를 수행하지 않는다. 추출 실패는 `UNAVAILABLE`으로 기록하고 원래 연결을 반환한다.
- `close()`는 원래 위임의 호출과 결과를 보존한다. 성공·실패한 시도를 구분하며 실패 후 실제로 재시도한 경우 같은 Lease에 연결한다. 이미 성공한 Lease의 후속 close가 두 번째 성공 종료를 만들지 않도록 한다. 확인되지 않은 반환은 열린 상태나 불완전 Lease로 남긴다.

## 이벤트 스키마 v1

UTF-8 JSONL. 파일마다 하나의 `captureId`와 시작 레코드를 사용한다. Writer가 완료할 수 있을 때 종료 레코드를 남긴다.

| 필드 | 의미 |
| --- | --- |
| `schemaVersion`, `captureId`, `eventId`, `type` | 스키마 버전 `1`, 파일의 캡처 ID, 캡처 내 고유 이벤트 ID, 이벤트 유형 |
| `startOffsetNanos`, `endOffsetNanos`, `durationNanos` | 캡처 시작 시점의 nanoTime을 뺀 정수 나노초. 구간은 `[start,end)`이며 `duration = end - start`. 순간 이벤트는 동일 시작·종료와 지속 시간 0 |
| `requestId?`, `transactionId?` | 호출 당시 관측한 요청·트랜잭션 ID. 컨텍스트가 없거나 연결을 입증할 수 없으면 생략 |
| `acquiredRequestId?`, `acquiredTransactionId?` | JDBC 호출 및 반납에서 보존하는 획득 당시 컨텍스트. 현재 호출 컨텍스트와 독립적으로 유지 |
| `acquireAttemptId?`, `leaseId?` | 논리 획득 시도 ID와 획득 성공으로 생성된 Lease ID. SQL 및 반환은 Lease ID로 연결 |
| `poolName?`, `jvmThreadId?` | 풀 이름과 관측 호출 시작 시점의 JVM 스레드 ID. 스레드 ID는 요청이나 Lease 식별자가 아니다 |
| `mysqlConnectionId?`, `mysqlSessionStatus?` | 서버 세션 ID와 `AVAILABLE`/`UNAVAILABLE`. `mysqlThreadId`는 별도 Performance Schema 식별자로 Slice 3에서 사용 |
| `outcome?`, `error?` | 작업 완료의 `SUCCESS`/`FAILURE` 등 결과. 오류는 예외 클래스, 안전한 SQLState, 숫자 vendor code로 제한 |

`?` 표시는 그 경계에서 관측하거나 적용 가능한 경우에만 존재한다. 이벤트 ID나 기록 순서로 인과관계를 보정하지 않는다. 단조 시계와 ID를 사용하고 캡처 경계를 넘어선 경우 불완전으로 표현한다.

| 유형 | 필수 내용 |
| --- | --- |
| `CAPTURE_START` | `utcAnchor`, 시작 오프셋 0, `javaVersion`, `screeVersion`, `bufferCapacity`, `drainTimeoutMillis` |
| `HTTP_REQUEST` | 요청 시작·종료, `requestId`, 메서드, 확인 가능한 라우트 템플릿·응답 상태 및 결과 |
| `TX_BOUNDARY` | `transactionId`와 `BEFORE_BEGIN`/`AFTER_BEGIN`/`BEFORE_COMMIT`/`AFTER_COMMIT`/`BEFORE_ROLLBACK`/`AFTER_ROLLBACK`, 후속 콜백의 결과와 실패 정보. 콜백 자체는 순간 이벤트 |
| `LEASE_ACQUIRE` | `acquireAttemptId`, 위임 시작·완료, 풀·결과. 성공 시 `leaseId` 및 세션 조회 상태, 관측한 요청·트랜잭션 연결 |
| `JDBC_EXECUTE` | `leaseId`, 실행 API 이름, 시작·종료와 결과. SQL 값이나 원문 없이 기록 |
| `JDBC_COMMIT` / `JDBC_ROLLBACK` | `leaseId`, 호출 종류, 실제 JDBC 호출 구간과 결과 |
| `JDBC_OTHER` | `leaseId`, 선택한 기타 JDBC API 이름, 호출 구간과 결과 |
| `LEASE_RELEASE` | `leaseId`, `close()` 호출 시작·종료 및 결과. 성공한 Lease 종료는 한 번만 표현 |
| `CAPTURE_END` | drain 구간, `observed`, `written`, `dropped`, `unwritten`, `openLeases`, `inFlight`, `writerFailed`, `drainTimedOut`과 `COMPLETE` 또는 `INCOMPLETE` |

정상 캡처 종료는 새 이벤트 접수를 닫고 제한 시간 내에 기록을 마무리한다. 큐가 가득 차면 대기 대신 드롭을 계수한다. 파일에 쓸 수 있을 때 시작과 종료 메타데이터를 데이터 큐와 별도로 기록한다. 종료 누락·잘린 줄·Writer 실패·드롭·drain 중단으로 빠진 증거는 불완전 상태로 취급한다. 파일이 쓰이지 않는 오류는 캡처 상태나 제한적인 진단으로 드러내며 JDBC 오류를 대체하지 않는다. 기본 데이터 보호는 [제품 계약](../SPEC.md#데이터와-증거)을 따른다.

## 테스트베드 및 완료 기준

| 시나리오 | 확인할 증거 |
| --- | --- |
| 실제 HTTP 읽기 트랜잭션 | 요청, Tx 콜백, 획득, SQL, 반납 ID 연결. 캡처 전후 동일 응답과 정리. 콜백과 JDBC 획득·종료·정리 실제 순서 기록 |
| 정상 쓰기·커밋 | `JDBC_COMMIT`, 반납과 DB 상태를 별도 연결에서 대조 |
| 의도적 쓰기 예외·롤백 | 원래 예외/응답, `JDBC_ROLLBACK`, 반납, DB에 변경이 없는지 확인 |
| 비트랜잭션 읽기 | 요청과 Lease 연결, 트랜잭션 ID 부재, 정상 반납 |
| 풀 크기 1에서 순차 재사용 | 서버 쪽 세션 ID는 같고 Lease ID는 다름. Testbed 전용 `CONNECTION_ID()` 또는 서버 측 세션 조회로 교차 확인 |
| 풀 크기 1에서 점유 후 획득 타임아웃 | 첫 획득과 반납은 정상, 두 번째 시도에는 실패 시간과 오류만 존재. 후속 획득으로 리소스 회수 확인 |
| 큐 포화·Writer 실패 | 제어한 Writer/작은 큐로 드롭·불완전 종료·원래 JDBC 결과를 확인하고, 종료 레코드 쓰기 불가 경로도 확인 |
| 예외 직후 동일 스레드의 다음 요청 | 제어된 스레드 재사용으로 이전 요청·Tx ID 누수 여부를 확인. begin 실패 경로 포함 |
| close 성공·실패·중복 호출 | 정상 반환을 실제 풀에서 확인. 위임 close 오류는 제어된 실패 주입으로 원래 예외, 종료 상태, 후속 close 동작을 확인 |
| 시간 및 데이터 계약 | 전체 이벤트의 구간·지속 시간, 원본 API와 이벤트 경계, 민감 SQL·바인딩·인증 정보·요청 값 누락 여부 확인 |

서버 세션 ID 채택 전 Connector/J와 HikariCP의 사용 버전 소스에서 `unwrap`과 `getId()` 호출 경로를 확인한다. 세션 ID 대조용 SQL은 Testbed에서 명시적으로 실행하고 무왕복 측정 구간에서 제외한다. 무왕복 검증은 격리 MySQL에서 기준선과 추출 경로를 비교해 서버 측 general log의 명령과 필요한 세션/프로토콜 관측을 확인한다. 풀 검증·초기화가 일으킨 통신은 동일 설정의 기준선에서 분리한다. Scree 출력만으로 통신 유무를 판단하지 않는다.

실제 MySQL 및 HikariCP에서 시나리오를 돌리고 관측한 결과와 한계를 STATUS에 기록한다. H2나 Mock 결과는 실제 세션·재사용 증거로 사용하지 않는다. 실패 주입, 시간 계산과 명시적인 예외 경로에는 제어된 테스트를 사용할 수 있다.

## 구현 후 학습 가이드

[로드맵의 학습 방식](../ROADMAP.md#코드-기반-학습)에 따라 실제 호출 스택과 테스트를 연결한다. 핵심은 JDBC 논리 연결과 물리 세션, HikariCP `ProxyConnection`/`ConcurrentBag`, Spring 리소스 바인딩과 Listener, 동적 프록시 또는 래퍼, 세션 ID의 생명주기, 단조 시간 및 비동기 기록·드롭이다.

[실제 코드 흐름](../../learning/01-lease-capture.md)과 [검증 결과](../../../results/slice-01.md)를 같이 볼 수 있다.
