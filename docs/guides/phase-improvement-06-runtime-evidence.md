# 커넥션 점유 중 커서와 JVM 대기를 구분하는 법

## 1. 해결할 문제

드라이버가 데이터를 나눠 가져오면 executeQuery 반환 뒤에도 next 호출이 오래 걸릴 수 있다. 같은 구간에 Redis 호출과 GC가 겹치면 SQL 실행 시간만으로 커넥션 반환이 늦어진 이유를 설명하기 어렵다.

## 2. 핵심 개념

next가 true를 반환할 때만 행을 한 번 센다. false와 실패도 호출 시간에는 포함된다. 행을 다시 방문하면 중복 집계되며 애플리케이션의 행 변환 시간은 별도다. JFR은 캡처 ID가 일치하는 시작과 종료 마커 사이에서 JFR 시각을 System.nanoTime 경과량으로 선형 보간하고 점유 구간과의 교집합을 구한다.

## 3. 설계 선택과 비용

| 이전 | 변경 후 |
|---|---|
| executeQuery 이후 커서 진행 횟수 미관측 | nextCalls=3, rows=1, nextFailures=1 |

JVM에 `-Dscree.resultSet=true -XX:StartFlightRecording=filename=app.jfr,settings=profile`을 주고 캡처 시작 전부터 기록한다. 종료 후 `scree runtime events.jsonl app.jfr`로 로컬 분석한다. JFR을 생략하면 기존 JSONL도 읽는다. 원본 JFR에는 민감 정보가 있을 수 있어 공유하지 않는다.

기본값은 커서 추적 해제다. 활성화하면 executeQuery와 getResultSet이 반환한 커서의 next마다 JDBC_OTHER 이벤트가 발생한다. 대량 조회에서는 버퍼 유실 여부와 completeness를 먼저 확인한다. 생성 키, 임의 위치 이동 및 unwrap 이후의 직접 호출은 관측 범위 밖이다.

동기 호출은 `CaptureExternalIo.observe(controller, CaptureExternalIo.Kind.REDIS, () -> client.get(key))`처럼 감싼다. GRPC, BROKER, OBJECT_STORAGE도 같은 방식으로 명시한다. 호출 인자와 반환값은 수집하지 않는다.

## 4. 구현 흐름

```text
ResultSet.next → JDBC_OTHER ─┐
동기 외부 호출  → EXTERNAL_IO ─┼→ leaseId별 집계 → runtime JSON
JFR marker + event time ─────┘
```

```java
long n = Math.min(end, to) - Math.max(start, from);
if (n > 0) totals.merge(kind, n, Long::sum);
```

## 5. 검증과 한계

첫 검증에서 UTC로 정렬하자 30ms 대기 겹침이 관측되지 않았다. 시작점만 맞춘 재검증에서도 REDIS는 30,910,300ns였지만 JFR 겹침은 비었다. 별도 JVM에서 약 400ms의 sleep이 JFR에서는 약 451ms로 나타나 양 끝점을 함께 보정했다. 단위 테스트에서 450ms를 400ms로 환산하고 5ms 원점을 적용하자 중간 지점은 205ms였다. 비선형 왜곡은 남을 수 있다. HikariCP와 H2로 1행 조회, 끝 도달, 닫힌 커서 호출을 재현했다. 30ms sleep을 넣은 REDIS 구간과 실제 JFR ThreadSleep의 양수 겹침, 다른 캡처 거부, 기본 설정 0회, 외부 예외 객체 보존과 민감 값 부재를 검사하는 통합 테스트를 추가했다. 보정 후 통합 판정은 양 OS의 CI에서 확인한다. GC 중단은 모든 점유에, 파일·소켓·스레드 대기는 획득 스레드에만 연결한다. 임계값 미만 이벤트나 스레드 이동은 빠질 수 있다. 같은 시간이 여러 항목에 포함되므로 배타적 시간 합계에 더하지 않는다.

## 6. 기술 블로그 초안

- **커넥션 점유 중 커서와 JVM 대기를 구분하는 법** — 증상 재현 → 측정 단위 선택 → 변경 전후 해석
- **JFR과 JDBC 관측을 결합할 때 중복 합산을 피하는 법** — 경계 사례 → 구현과 비용 → 검증 방법과 남은 한계
