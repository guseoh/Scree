# 트래픽이 늘면 SQL도 느려진 걸까

## 1. 해결할 문제

한 요청이 SQL 하나를 실행한다면 요청 수가 두 배가 될 때 총 실행 시간도 두 배에 가까워진다. 이 변화만 보고 코드 회귀를 선언하면 정상적인 처리량 증가를 벌점으로 취급한다.

## 2. 핵심 개념

한 SQL의 총시간을 실행 수로 나누면 실행당 시간, 실행 수를 전체 HTTP 요청 수로 나누면 호출 빈도가 된다. 요청이 없으면 빈도는 알 수 없으므로 비워 둔다. 지문별 수치에는 라우트 구성 변화나 배치 실행도 영향을 준다.

## 3. 설계 선택과 비용

| 이전 | 변경 후 |
|---|---|
| 요청 1→2, 같은 비용의 SQL 1→2는 REGRESSED | 실행당 시간 동일, 빈도 1→1은 UNCHANGED |

CompareEngine은 실행당 시간에 5%를 넘는 변화가 있으면 이를 우선하고 그 안에서 빈도를 비교한다. 총시간은 자원 소비 해석을 위해 유지했다. 실행 구간과 시나리오를 맞춘 뒤 k6 handleSummary에서 JSON.stringify(data)를 파일로 내보내고 다음 설정으로 `scree load-check config.json`을 실행한다.

```json
{"route":"POST /api/orders/checkout",
 "base":[{"events":"before.jsonl","summary":"base-k6.json"}],
 "target":[{"events":"after.jsonl","summary":"target-k6.json"}],
 "maxSqlPerRequest":5,"maxWaitP95Ms":20,"maxHttpP95Ms":100}
```

각 배열에 같은 조건의 실행 쌍을 추가하면 최소·중앙·최대가 나온다. k6 HTTP P95는 전체 부하, SQL과 풀 대기는 선택한 라우트 기준이다. 실행별 P95의 중앙값은 전체 요청을 합친 P95와 다르다.

## 4. 구현 흐름

```text
k6 summary + events.jsonl → LoadCheck.group → median(target) → exit code
```

```java
return requests == 0 ? null : (double) count / requests;
```

## 5. 검증과 한계

회귀 테스트에서 요청과 SQL을 모두 두 배로 늘린 결과는 UNCHANGED였다. 합성 k6 P95 91ms는 기준 90ms에서 종료 코드 1, 100ms에서 0이었고 필수 지표가 없으면 2였다. 실제 k6 트래픽은 생성하지 않았다. 구간 대응은 사용자가 지정한 파일 쌍에 의존한다.

## 6. 기술 블로그 초안

- **트래픽이 늘면 SQL도 느려진 걸까** — 증상 재현 → 측정 단위 선택 → 변경 전후 해석
- **k6와 JDBC 캡처를 묶어 CI에서 검증하기** — 경계 사례 → 구현과 비용 → 검증 방법과 남은 한계
