# Slice 1 검증 결과

## 환경 및 재현

2026-12-11 Windows PowerShell에서 `origin/main`의 `84a780f`를 기준으로 한 `codex/slice-1-lease-capture`의 최종 구현을 검증했다. JDK 25, Gradle 9.5.1, Spring Boot 4.1.0, Spring Framework 7.0.8, HikariCP 7.0.2, Connector/J 9.7.0, Jackson 3.1.4, Testcontainers 2.0.5를 사용했다. 실제 서버는 MySQL 8.4.9이며 로컬 검증 이미지의 manifest digest는 `sha256:c36050afdca850f23cef85703f84c7531a5ae155a11b5ee1c60acb09937c4084`다.

```powershell
.\gradlew.bat --no-daemon build :testbed:integrationTest
```

`BUILD SUCCESSFUL`. Capture 단위 테스트 5건과 실제 MySQL 통합 테스트 4건이 통과했다. [브랜치 CI](https://github.com/guseoh/Scree/actions?query=branch%3Acodex%2Fslice-1-lease-capture)에서는 Linux와 Windows 빌드 및 Linux의 MySQL 통합 작업을 확인할 수 있다.

## 관측한 결과

| 검증 | 실행 결과 |
| --- | --- |
| HTTP 요청·Tx·Lease·SQL | 실제 Servlet 요청에서 획득·실행·JDBC 종료·반납이 같은 Lease에 연결됐다. 캡처 활성화 전후 조회 응답이 동일했다. 비트랜잭션 요청에는 Tx ID가 없었다. |
| 실제 Spring 콜백 순서 | `BEFORE_BEGIN → LEASE_ACQUIRE → AFTER_BEGIN` 순서를 확인했다. 정상 커밋과 롤백에서 해당 JDBC 호출은 Spring의 before와 after 사이에 있었고, 반납은 after 콜백 이후였다. 반납의 현재 Tx ID는 비어 있고 획득 당시 ID는 보존됐다. |
| 커밋과 롤백 | 별도 DB 연결에서 정상 쓰기는 한 행이 유지됐고, 롤백한 행은 남지 않았음을 확인했다. 요청의 롤백 응답은 HTTP 409였다. |
| 물리 연결 재사용 | 풀 크기 1에서 두 Lease의 `mysqlConnectionId`는 서버 `CONNECTION_ID()`와 각각 일치했다. 두 Lease ID는 달랐고 정상 반납 후 활성 연결 수는 0이었다. |
| 추가 왕복 | 같은 실물 연결에서 `getId()` 경로를 두 번 실행했을 때 서버 일반 로그 명령 수와 Performance Schema 소켓 양방향 바이트의 변화량이 모두 0이었다. 같은 연결에서 실행한 양성 대조군 `SELECT 1`은 세 관측치를 모두 증가시켰다. |
| 획득 타임아웃 및 예외 격리 | 점유 중 실제 Hikari 타임아웃이 발생했고 실패에 Lease ID가 없었다. 후속 획득은 성공했다. Spring begin 실패 직후 동일 Servlet 스레드의 다음 요청에는 이전 요청·Tx ID가 남지 않았다. |
| JDBC 위임 | 실제 Statement의 배치와 Statement·PreparedStatement·CallableStatement 쿼리를 실행했다. Statement에서 얻는 Connection은 해당 Lease 래퍼였다. 사용자·암호 획득 오버로드는 Hikari의 예외 종류와 SQLState를 보존했다. |
| 반납 및 Writer 실패 | 실제 풀 정상·중복 반납과 제어된 위임 close 실패 후 재시도를 확인했다. 작은 큐에서 드롭을 계수했고 Writer 실패와 제한 시간 초과에서 캡처 상태가 성공으로 표시되지 않았다. |
| 시간·데이터 보호 | 캡처 전체의 구간, 지속 시간, 이벤트 ID와 시작·종료 레코드를 검증했다. 테스트가 공급한 SQL 원문·바인딩 값·요청 값·인증 정보·원시 오류 메시지는 JSONL에서 발견되지 않았다. |

첫 통합 컴파일에서 테스트가 사용하는 Connector/J 타입을 테스트 컴파일 경로에 명시했다. 첫 통합 실행에서는 풀 이름과 테스트 암호가 겹쳐 데이터 보호 검사가 오탐을 냈다. 값 분리 후 최종 실행에서 같은 검사에 통과했다.

## 범위

실험은 동기 Servlet, 단일 HikariCP DataSource, Spring `JdbcTransactionManager`와 격리된 MySQL 8.4.9에서 수행했다. 비동기·중첩 트랜잭션의 완전한 귀속, 상용 앱 부착, 계측 오버헤드, 락·시간 분석은 이번 검증 범위 밖이다. 원시 캡처와 일반 로그는 검증 자료로 커밋하지 않았다.
