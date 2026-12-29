# Scree 부하 및 브라우저 검증 (2026-12-30 KST)

대상은 main `d8b249c`의 Spring Boot testbed다. Windows, JDK 25, 임시 MySQL 8.0.42, HikariCP 1개, k6 2.4.0을 한 컴퓨터에서 실행했다. Docker가 꺼져 있어 로컬 MySQL을 별도 데이터 디렉터리로 초기화했다. 기존 DB는 사용하지 않았다.

## 실행 조건

`gradlew --offline :testbed:bootJar :server:installDist` 및 `npm --prefix ui run build` 후 테스트베드에 MySQL 커넥터를 런타임으로 제공했다. 기본 스키마의 주문 3건과 품목 4건을 사용했다. 제어 API와 NORMALIZED, `-Dscree.callSites=true`, `-Dscree.resultSet=true`를 켰다. 준비 요청은 측정에서 제외했다.

각 실행마다 캡처를 시작하고 `k6 run --vus V --iterations N -e LABEL=이름 run.js`를 실행한 뒤 중지했다. V=1, N=40과 V=4, N=160을 번갈아 3회씩 실행했다. 실행당 약 2~3초로 지속 부하나 최대 처리량 실험은 아니다.

```js
import http from 'k6/http';
import {check,sleep} from 'k6';
export const options={thresholds:{checks:['rate==1'],http_req_failed:['rate==0']}};
export default function(){
 const res=http.get('http://127.0.0.1:18423/jpa/orders/n-plus-one');
 check(res,{'HTTP 200 + four items': r=>r.status===200 && r.body==='4'});
 sleep(0.04);
}
export function handleSummary(data){return { [__ENV.LABEL+'.json']:JSON.stringify(data) };}
```

## 실측

| 회차 | VU | 요청 성공 | HTTP P95 (ms) | 기록 이벤트 |
| --- | ---: | ---: | ---: | ---: |
| 1 | 1 | 40/40 | 19.13 | 1,240 |
| 1 | 4 | 160/160 | 34.23 | 4,960 |
| 2 | 1 | 40/40 | 12.92 | 1,240 |
| 2 | 4 | 160/160 | 16.29 | 4,960 |
| 3 | 1 | 40/40 | 9.83 | 1,240 |
| 3 | 4 | 160/160 | 13.10 | 4,960 |

6개 캡처 모두 COMPLETE였다. 18,600개 이벤트 중 드롭·미기록·관측 실패·SQL 분석 실패는 각각 0건이었다. 가상 사용자 1명과 4명의 실행별 P95 중앙값은 HTTP 12.92 → 16.29ms, 풀 획득 대기 0.03 → 2.93ms였다. 요청당 SQL은 두 그룹 모두 4회였다.

JDK 25로 `scree load-check config.json`을 실행했다. 각 그룹의 캡처와 k6 요약을 회차별로 짝지었고 대상 중앙값 기준 SQL 4회, 대기 100ms, HTTP 300ms에서 종료 코드 0을 확인했다. 검증용으로 정한 임시 기준이다. 회차별 편차가 크고 같은 코드를 사용했으므로 코드 변경에 따른 성능 차이로 해석할 수 없다.

## 브라우저

실제 캡처를 가져온 뒤 연결 설정에서 제어 경로 `/internal/scree`를 포함해 저장하고 앱 연결 및 IDLE을 확인했다. 내장 브라우저에서 다음을 검사했다.

- 4 VU 3회차 개요에서 Lease 160개, 물리 세션 1개, 최대 점유 1/1, 획득 대기 P95 0.93ms와 대기 목록을 확인했다.
- 타임라인의 막대를 클릭해 Lease 12의 요청 흐름 28건, 획득 대기 8.30ms, 점유 9.06ms, OrderController와 OrderService 호출 위치, ResultSet.next의 행과 종료 이벤트를 확인했다.
- 품목 조회는 요청당 3회였다. N+1 임계값 5에서는 후보 0개, 3에서는 후보 1개와 의심 요청 160개가 나타났다. 반복 쓰기 탭은 빈 상태였다.
- 3회차 비교에서 요청당 횟수는 3→3, 1→1이었다. 평균 실행 시간은 각각 0.51→0.60ms, 0.51→0.58ms로 두 지문 모두 REGRESSED였다. UNCHANGED 필터는 0개를 표시했다. 브라우저 콘솔 경고와 오류는 없었다.

원본 캡처와 DB, 원시 로그는 저장소에 포함하지 않았다.
