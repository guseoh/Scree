# Slice 1 학습 가이드 · 요청에서 커넥션 반납까지

`GET /entries/1` 한 건을 따라가며 Scree가 어느 경계를 관측하는지 확인한다. [TestbedMysqlTest](../../testbed/src/integrationTest/java/io/github/guseoh/scree/capture/TestbedMysqlTest.java)의 `httpReadCommitRollbackAndDirectReadCorrelateOnTheServletThread()`가 같은 흐름을 실제 Spring Boot, HikariCP 및 MySQL에서 실행한다.

## 1. 요청 ID가 트랜잭션과 연결되는 위치

[TestbedConfiguration](../../testbed/src/main/java/io/github/guseoh/scree/testbed/TestbedConfiguration.java)의 `dataSource()`는 캡처를 켰을 때 HikariCP 바로 위에 `InstrumentedDataSource`를 둔다. `transactionManager()`는 같은 DataSource를 `JdbcTransactionManager`에 전달하고 Listener를 붙인다. [EntriesController](../../testbed/src/main/java/io/github/guseoh/scree/testbed/EntriesController.java)의 `readInTransaction()`은 `TransactionTemplate`으로 실제 JDBC 트랜잭션을 시작한다.

[CaptureRequestFilter](../../capture/src/main/java/io/github/guseoh/scree/capture/CaptureRequestFilter.java)의 `doFilterInternal()`이 먼저 요청 ID를 열고, [CaptureTransactionListener](../../capture/src/main/java/io/github/guseoh/scree/capture/CaptureTransactionListener.java)의 `beforeBegin()`이 Tx ID를 올린다. 이 순서 덕분에 Spring이 `doBegin()`에서 커넥션을 먼저 빌려도 획득 이벤트에 두 ID가 들어간다. Filter는 마지막에 이전 ThreadLocal을 복구한다. [CaptureContext](../../capture/src/main/java/io/github/guseoh/scree/capture/CaptureContext.java)의 `beginTransaction()`과 `endTransaction()`은 트랜잭션 스코프를 관리한다. 트랜잭션 시작 실패 테스트는 같은 Servlet 스레드에서 다음 요청의 ID에 이전 Tx가 섞이지 않는지 확인한다.

## 2. 획득 시간에서 물리 세션 식별을 분리하는 이유

[InstrumentedDataSource](../../capture/src/main/java/io/github/guseoh/scree/capture/InstrumentedDataSource.java)의 `acquire()`는 풀에 위임한 직전부터 반환 또는 예외까지를 잰다. 성공하면 별도의 Lease ID를 발급하고, 완료 시각을 먼저 기록한 뒤 [ConnectorJSessionId](../../capture/src/main/java/io/github/guseoh/scree/capture/ConnectorJSessionId.java)의 `read()`를 호출한다. 이 순서 때문에 세션 조회나 래퍼 생성 비용이 풀 획득 구간에 합쳐지지 않는다.

HikariCP `ProxyConnection.unwrap()`은 호환되는 내부 delegate를 반환한다. Connector/J `ConnectionImpl.getId()`는 `CoreSession.getThreadId()`에서 읽고, 이 메서드는 MySQL 프로토콜 객체가 보유한 서버 연결 정보를 참조한다. 풀 크기 1로 두 번 빌려 보면 서버 연결 ID는 같고 Lease ID는 각각 다르다. Hikari 내부 `recycle()`은 풀의 세부 동작을 이해할 때 참고하며 Scree 이벤트의 시간 경계는 애플리케이션이 부른 JDBC API에 있다. [HikariCP ProxyConnection 7.0.2](https://github.com/brettwooldridge/HikariCP/blob/HikariCP-7.0.2/src/main/java/com/zaxxer/hikari/pool/ProxyConnection.java), [Connector/J ConnectionImpl 9.7.0](https://github.com/mysql/mysql-connector-j/blob/9.7.0/src/main/user-impl/java/com/mysql/cj/jdbc/ConnectionImpl.java), [Connector/J CoreSession 9.7.0](https://github.com/mysql/mysql-connector-j/blob/9.7.0/src/main/core-impl/java/com/mysql/cj/CoreSession.java)

## 3. 같은 대여의 SQL, 커밋, 반납 연결

[JdbcLease](../../capture/src/main/java/io/github/guseoh/scree/capture/JdbcLease.java)의 `invokeConnection()`이 커넥션 메서드를 분류한다. `wrapStatement()`가 Statement의 실행을 같은 Lease에 연결하고, `observe()`가 호출 결과와 경과 시간을 남긴다. `invokeDelegate()`는 리플렉션이 감싼 예외에서 원래 드라이버 예외를 꺼내 전달한다. 첫 성공 `close()`가 Lease 종료를 만든다. 실패한 `close()` 뒤에 재시도하면 같은 Lease ID를 사용한다.

통합 테스트에서 확인하는 호출 순서는 아래와 같다. `setAutoCommit` 같은 기타 JDBC 작업은 설명을 위해 생략했다.

```text
HTTP_REQUEST 시작
  BEFORE_BEGIN → LEASE_ACQUIRE → AFTER_BEGIN
  → JDBC_EXECUTE
  → BEFORE_COMMIT → JDBC_COMMIT → AFTER_COMMIT
  → LEASE_RELEASE
HTTP_REQUEST 종료
```

Spring은 `afterCommit()` 호출 후 JDBC 리소스를 정리한다. 이 시점에 Listener의 현재 Tx 스코프는 이미 닫혔다. `LEASE_RELEASE`의 `acquiredTransactionId`와 `leaseId`로 처음 빌린 곳을 찾을 수 있다. 롤백도 JDBC 호출과 Spring 콜백을 각각 비교한다. 순서는 JSONL 줄 번호 대신 단조 시간과 ID로 확인한다. [Spring Transaction Manager 7.0.8](https://github.com/spring-projects/spring-framework/blob/v7.0.8/spring-tx/src/main/java/org/springframework/transaction/support/AbstractPlatformTransactionManager.java), [Spring JDBC Transaction Manager 7.0.8](https://github.com/spring-projects/spring-framework/blob/v7.0.8/spring-jdbc/src/main/java/org/springframework/jdbc/datasource/DataSourceTransactionManager.java)

## 4. 기록기 실패가 생겼을 때 읽을 신호

[CaptureSession](../../capture/src/main/java/io/github/guseoh/scree/capture/CaptureSession.java)의 `record()`는 `offer()`로 유한 큐에 이벤트를 전달하고, `writeCapture()`는 별도 스레드에서 JSONL을 저장한다. `close()`가 새 접수를 닫은 뒤 설정한 시간만큼 drain을 기다린다. 드롭·미기록·미반납·진행 중 작업이 있으면 종료 상태를 `INCOMPLETE`로 남긴다. Writer가 종료 줄을 쓸 수 없을 때는 호출자가 `summary()`를 통해 실패를 확인할 수 있다. [CaptureFailureTest](../../capture/src/test/java/io/github/guseoh/scree/capture/CaptureFailureTest.java)의 Writer 제어 테스트에서 큐를 채우거나 I/O를 실패시켜도 JDBC 위임과 예외 전달이 이어지는 경로를 확인한다.

## 직접 확인하기

JDK 25와 Docker로 다음 테스트를 실행한다. 통합 테스트는 MySQL 8.4.9를 임시로 띄우고 별도 관측 연결로 실제 데이터와 서버 트래픽을 확인한다.

```powershell
.\gradlew.bat --no-daemon :capture:test :testbed:integrationTest
```

Unix에서는 `sh ./gradlew --no-daemon :capture:test :testbed:integrationTest`를 사용한다. 실제 통과 시나리오와 범위는 [검증 결과](../../results/slice-01.md)를 참조한다. 세션 ID 실험에서 서버 일반 로그와 Performance Schema 소켓 바이트 증가량을 비교하는 메서드는 `connectorSessionIdDoesNotSendSqlOrProtocolTrafficOnTheHeldLease()`다. 같은 연결의 `SELECT 1`이 두 관측치를 모두 증가시키는 양성 대조군으로 쓰인다.

직접 JSONL 파일을 열어 보려면 격리된 MySQL에 Testbed용 DB·계정을 준비한다. `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`를 환경 변수로 지정하고 `SPRING_SQL_INIT_MODE=always`를 설정하면 Testbed가 [픽스처](../../testbed/src/main/resources/schema.sql)를 준비한다. 파일이 없는 `captures/lease.jsonl` 경로를 골라 실행한 뒤 `GET http://localhost:8080/entries/1`을 호출한다. 종료 후 JSONL을 읽고 값을 비교한다.

```powershell
$env:SCREE_CAPTURE_PATH = 'captures/lease.jsonl'
.\gradlew.bat --no-daemon :testbed:bootRun
```

## 이해 점검

1. 동일한 `mysqlConnectionId`가 붙은 두 획득의 대기와 점유를 각각 비교하려면 어떤 이벤트와 식별자를 쓰는가?
2. `AFTER_COMMIT`에 Tx ID가 있고 `LEASE_RELEASE`의 현재 Tx ID는 비어 있는 이유는 무엇인가?
3. `LEASE_ACQUIRE`가 실패했을 때 Lease ID가 없는 이유와 `LEASE_RELEASE`가 실패했을 때 Lease ID가 남는 이유는 각각 무엇인가?
4. `CAPTURE_END`가 없거나 `dropped > 0`이면 다음 분석에서 어떤 시간 해석을 보류해야 하는가?

심화 주제로는 LazyConnectionDataSourceProxy의 지연 획득, Spring 트랜잭션 일시중단·재개, HikariCP의 내부 borrow/requite 시간, `unwrap`으로 반환된 벤더 객체의 관측 범위가 있다. 현재 검증은 동기식 Servlet과 단일 주요 DataSource의 격리된 Testbed에 한정된다.
