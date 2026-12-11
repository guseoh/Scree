# Scree 아키텍처

## 책임과 의존 방향

| 영역 | 책임 | 의존 경계 |
| --- | --- | --- |
| Capture | 동기 요청·트랜잭션 컨텍스트, JDBC 획득·대여·호출·반납, MySQL 세션 식별, 이벤트 기록과 캡처 상태 | Spring/JDBC 연동을 이곳에 둔다. Analyzer에 의존하지 않는다. |
| Analyzer | JSONL 해석, Lease 복원, 배타적 시간 분해, 손실 처리, 세션·락 상관관계, 분석 결과 | Spring 또는 Connector/J 없이 캡처 아티팩트를 읽는다. |
| Testbed | 실제 Spring Boot·HikariCP·MySQL 실험, 회귀·통합 검증, 부하 및 오버헤드 측정 | 필요한 제품 코드를 사용한다. 제품은 Testbed에 의존하지 않는다. |

공유 경계는 버전이 지정된 JSONL 계약이다. 공용 Java 모델의 필요가 생기면 외부 프레임워크 의존성이 없는 모듈을 검토한다. Slice 1에서 Capture와 Testbed만 도입하며 모듈은 해당 책임을 구현하는 시점에 생성한다.

## JDBC 경계

```text
Application
  → Spring Transaction Manager
  → Optional LazyConnectionDataSourceProxy
  → Scree Instrumented DataSource
  → HikariDataSource
  → MySQL Connector/J
  → MySQL Server
```

- 획득 API 호출 시작과 완료를 구분하고 성공할 때만 Lease를 발급한다. JDBC 호출 시작·종료와 `close()` 시작·완료를 따로 잰다.
- 완전한 Lease의 초기 점유 경계는 계측 DataSource 획득 성공 경계부터 첫 성공한 위임 `close()`의 완료까지다. 반납 호출 자체는 별도로 남기며, 그 구간의 분석상 귀속은 Slice 2에서 검증한다. HikariCP 내부 `ConcurrentBag`의 borrow/requite 시점과는 측정 경계가 다를 수 있다.
- `leaseId`는 연결 래퍼가 소유한다. 요청·트랜잭션 컨텍스트에만 제한적으로 ThreadLocal을 사용하고 예외 경로에서도 이전 값을 복구하거나 제거한다. 물리 세션 ID는 복수 Lease에 걸쳐 재사용될 수 있다.

## 시간과 분석

같은 JVM의 경과 시간은 `System.nanoTime()` 차분으로 계산한다. Wall clock은 외부 관측을 연결하는 보조 앵커이며 외부 프로세스와 nanoTime 값을 직접 비교하지 않는다. 비동기 기록을 허용하므로 JSONL 줄 순서로 인과를 정하지 않는다.

Slice 2의 배타적 분류 후보는 `JDBC_EXECUTE`, `JDBC_COMMIT_ROLLBACK`, `JDBC_OTHER`, `EXTERNAL_IO_OBSERVED`, `NON_JDBC_RESIDUAL`, `UNKNOWN`이다. 완전한 Lease에서 모든 구간을 중복 없이 합산해 점유 시간과 대조하고, 기준 계측과도 교차 검증한다. 원본 이벤트는 커밋과 롤백을 구분한다. JDBC API 경과 시간에는 드라이버와 네트워크 비용이 들어갈 수 있다. 잔여 구간의 활동은 별도 근거가 있을 때만 귀속하며, 유실·모호한 구간은 불완전 또는 `UNKNOWN`으로 표현한다.

## MySQL 락 관측

Slice 3에서는 별도 모니터링 연결을 우선 사용한다. Performance Schema의 `data_lock_waits`, `data_locks`와 `threads`를 통해 blocker/waiter와 세션 식별자를 연결한다. `threads.THREAD_ID`와 `PROCESSLIST_ID`를 구분하고 관측 서버, 세션 및 Lease 구간이 맞을 때 매핑한다. 폴링 시작·종료 범위, 미관측 구간, 모호한 매핑을 보존한다. 락 관측은 독립 근거로 남기고 JDBC 호출의 경과 시간에서 추정 락 시간을 차감하지 않는다. [MySQL 8.4 Performance Schema Lock Tables](https://dev.mysql.com/doc/refman/8.4/en/performance-schema-lock-tables.html)

## 캡처 실패 처리

유한 큐로 JDBC 경로와 파일 기록을 분리한다. 큐 드롭, Writer 오류, 종료 시 미기록 이벤트, 반납 실패와 미반납 Lease를 드러낸다. 원래 JDBC 호출 결과, 예외, 정리 동작을 유지한다. 안전한 데이터 경계는 [제품 계약](development/SPEC.md#데이터와-증거), 구체적인 최초 이벤트 계약은 [Slice 1](development/slices/01-lease-capture.md)에 정의한다.
