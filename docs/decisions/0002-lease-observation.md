# ADR 0002 · JDBC Lease 관측과 캡처 종료

**상태** Slice 1에 적용. 실행 증거는 [검증 결과](../../results/slice-01.md)에 있다.

풀 포화의 원인을 조사하려면 획득 호출의 대기, 성공한 Lease 수명, JDBC 작업 및 Spring 트랜잭션을 같은 캡처에서 연결할 수 있어야 한다. Slice 1 Testbed는 `JdbcTransactionManager`, HikariCP, Connector/J을 한 DataSource 경계에 연결한다.

## 선택

- `InstrumentedDataSource`가 HikariCP의 두 획득 오버로드를 감싸고, 성공한 연결만 `JdbcLease`의 JDBC 인터페이스 프록시로 반환한다. 획득 오류와 Lease, 두 종류의 Spring/JDBC 종료 경계를 개별 이벤트로 보존한다. Statement가 위임 연결을 돌려주는 경로는 동일한 애플리케이션 연결 래퍼로 되돌린다. 명시적인 벤더 `unwrap`은 원래 JDBC 접근을 보존하며 계측 밖 호출을 허용한다.
- Connector/J의 `JdbcConnection.getId()`에서 이미 보유한 물리 세션 번호를 읽는다. 실패하면 `UNAVAILABLE`을 남기고 획득한 연결을 사용한다. 별도 SQL을 사용하면 진단을 위해 왕복과 서버 작업이 추가되므로 제품 경로에서 사용하지 않는다.
- JDBC 실행자와 Writer 사이에 유한 큐를 둔다. 드롭이 생겨도 드라이버 호출 결과를 유지하고 Writer가 종료 요약에 유실과 미반납 상태를 담는다. Writer가 요약을 저장하지 못하면 `CaptureSession.summary()`로 실패 상태를 확인한다. 캡처는 시작 시 새 경로에서 열며 기존 파일을 보호한다.

datasource-proxy를 사용하면 범용 JDBC 위임의 작성량을 줄일 수 있다. 이 Slice는 Lease ID 소유, `close()` 재시도, 계측 실패 격리, 호출 경계 측정까지 한 구현에서 확인하기 위해 직접 래퍼를 선택했다. 그 비용으로 JDBC 표면의 위임 의미와 우회 경로를 직접 점검해야 한다. `ResultSet` 작업, 애플리케이션이 직접 꺼낸 벤더 객체의 호출, 풀 내부 작업은 캡처 구간 밖이다. 중첩·일시중단·재개로 부모 Tx를 안전하게 연결할 수 없으면 해당 JDBC 호출의 Tx ID를 생략한다.

쓰기 지연 시 캡처는 불완전할 수 있다. 계측 오버헤드와 추가 JDBC 표면은 제어 실험이나 실제 부착에서 요구가 확인되면 다시 평가한다.
