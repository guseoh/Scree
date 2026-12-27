# 경쟁 서비스·사용자 후기 조사와 Scree 개선안

조사일 2026-12-27. Scree와 겹치는 도구의 기능, 한계, 실제 사용자 의견을 모으고 거기서 나온 개선안을 우선순위로 정리했다.

## 결론

1. **가장 가까운 경쟁 제품은 BootUI다.** 요청별 반복 SQL, 풀 수요와 크기 판단, 트랜잭션 안의 외부 호출, 이전 실행과의 비교, MySQL 세션 차단 관계, MCP까지 이미 제공한다. "로컬에서 N+1과 풀을 보여준다"나 "전후를 비교한다"만으로는 차별화되지 않는다.
2. **Scree가 앞설 수 있는 곳은 두 가지다.** 부하가 도는 동안 락을 계속 관측해 기다린 쪽과 막은 쪽을 각각의 Lease·요청·SQL에 연결하는 것, 그리고 Lease마다 점유 시간을 겹치지 않게 100% 분해하는 것이다. 읽은 문서 범위에서 이 둘을 제공하는 다른 도구는 찾지 못했다. BootUI의 MySQL 화면은 사용자가 누를 때 한 번 읽는 방식이고, 앱의 Lease와 연결한다는 설명은 없다.
3. **사용자가 반복해서 겪는 문제는 "누가 커넥션을 쥐고 있는지 모른다"이다.** 풀 지표는 고갈 사실만 알려 주고 원인 코드는 사람이 찾아야 했다.
4. **측정 코드가 서비스를 망가뜨리지 않는 것이 어떤 기능보다 먼저다.** IN 값 1만 개에서 요청이 500으로 실패했고, 이 조사 뒤 1순위로 고쳤다. 다음 순위는 [추천 순서](#추천-순서)에 있다.

## 조사 방법과 한계

- 제품 문서, GitHub 저장소와 이슈, Hacker News 댓글, 개인 개발 블로그를 읽었다. 저장소 수치는 조사일의 GitHub API 값이다.
- 근거 수준을 세 단계로 표시한다. **[원문]** 은 페이지나 이슈를 직접 읽은 것, **[요약]** 은 검색 결과 요약만 본 것, **[벤더]** 는 판매자나 경쟁사가 쓴 것이다.
- G2, Capterra, GetApp은 자동 접근을 막아(HTTP 403) 후기 원문을 읽지 못했다. 이 사이트의 평가는 모두 [요약]이며 인용 전에 직접 확인해야 한다.
- WhaTap, 제니퍼, Scouter는 커넥션 점유를 다룬 독립 후기를 찾지 못했다. JDBCLens와 Digma도 독립 후기가 거의 없다. 이들의 장단점은 문서로 확인한 기능에 한정한다.
- Reddit에서는 관련 글을 찾지 못했다. 후기는 표본이 작아 "이런 불편이 실제로 있다"는 근거일 뿐, 비율이나 만족도를 뜻하지 않는다.

## 서비스별 장단점

### 로컬 개발·진단 도구

| 도구 | 현황 | 장점 | 단점·한계 | Scree에 주는 의미 |
| --- | --- | --- | --- | --- |
| [BootUI](https://github.com/jdubois/boot-ui) | ★368, 2026-12-22 갱신 | 요청별 반복 SELECT, 한 요청의 동시 커넥션 수, 풀 수요와 크기 판단, 트랜잭션 안의 원격 호출, 이전 실행 비교, MySQL 세션 차단 관계, 점검 결과의 CI 차단, 로컬 MCP [[원문](https://github.com/jdubois/boot-ui/blob/main/docs/features/runtime-insights.md)] | 앱 안에서 돌고 로컬 개발에서만 켜진다. 자체 측정에서 기록 기능의 처리량 손실이 12.1%와 16.8%로 목표 10%를 넘었다 [[원문](https://github.com/jdubois/boot-ui/blob/main/docs/KNOWN-LIMITATIONS.md)] | 직접 경쟁자. 풀 크기 판단과 "한 요청의 동시 커넥션"은 따라잡고, 부하 중 락 원인 연결과 시간 분해로 구분한다 |
| [JDBCLens](https://github.com/vesas/jdbc-lens) | ★3, v0.1.0 | 호출 위치로 SQL을 묶어 N+1을 찾고 파일 하나짜리 HTML 보고서를 만든다 [원문] | 초기 버전. README에 풀·락·트랜잭션 분석이 없다 | 호출 위치별 묶음과 단일 HTML 보고서를 참고한다 |
| [Digma](https://github.com/digma-ai/digma) | ★409, 2025-09 이후 갱신 없음 | IDE에서 실행 문제를 코드 옆에 보여준다 [원문] | 2026년 [JetBrains에 인수](https://burklandassociates.com/client-news/)됐다는 외부 소식지 기록이 있고, [Digma 사이트](https://digma.ai/)도 JetBrains AI Platform의 일부라고 소개한다 [요약]. 정확한 날짜와 JetBrains 발표는 확인하지 못했다 | 독립 제품의 미래가 불확실하다. IDE 연동은 서두르지 않는다 |
| [JProfiler](https://www.ej-technologies.com/jprofiler/whatsnew161) | 상용 | SQL 문장별 시간과 스택, 커넥션 누수 보기. 2026-04부터 [MCP 서버](https://www.ej-technologies.com/blog/2026/04/jprofiler-16-1-ai-agents-can-now-profile-your-java-applications/) 제공 [벤더] | 라이선스가 필요하고 MCP 기록은 [단순한 상황에 맞다](https://www.ej-technologies.com/resources/jprofiler/help/doc/main/mcp.html)고 스스로 밝힌다 | AI 도구가 읽을 수 있는 출력이 시장의 새 기준이 되고 있다 |
| [IntelliJ Hibernate Debugger](https://www.jetbrains.com/help/idea/hibernate-debugger.html) | 상용 기능 | 디버깅 중 트랜잭션별 N+1 후보를 보여준다 [요약] | 디버거로 한 요청씩 보는 방식이라 부하 상황의 풀 경합은 대상이 아니다 | 부하 상황 분석은 Scree의 자리다 |

### 라이브러리·테스트 도구

| 도구 | 현황 | 장점 | 단점·한계 | Scree에 주는 의미 |
| --- | --- | --- | --- | --- |
| [datasource-micrometer](https://github.com/jdbc-observations/datasource-micrometer) | ★112, v2.3.1 | JDBC 호출을 표준 관측 데이터로 내보낸다 | 큰 ResultSet에서 [메모리가 급증](https://github.com/jdbc-observations/datasource-micrometer/issues/72)했고, 수동 DataSource 구성에서 [같은 SQL이 두 번 기록](https://github.com/jdbc-observations/datasource-micrometer/issues/123)됐다 [원문] | 이중 계측을 감지해 알려야 한다 |
| [datasource-proxy](https://github.com/jdbc-observations/datasource-proxy), [P6Spy](https://github.com/p6spy/p6spy) | ★778 / ★2232 | 붙이기 쉽고 SQL 로그를 바로 본다 | 묶음과 해석은 로그를 읽는 사람 몫이다. P6Spy의 최신 정식 버전은 2020년 3.9.1이다 | 분석 화면이 Scree의 가치다 |
| [QuickPerf](https://github.com/quick-perf/quickperf) | ★542, 1.2.0 | `@ExpectSelect(1)`처럼 테스트에서 SQL 수를 강제한다 [원문] | 테스트 안의 SQL이 대상이며 풀 경합은 보지 않는다 | JUnit에서 바로 쓰는 검사가 필요하다 |
| [FlexyPool](https://github.com/vladmihalcea/flexy-pool) | ★1181 | 풀 크기를 측정값으로 조정한다 | 원인 SQL이나 락은 다루지 않는다 | 풀 크기 모의 계산의 참고 구현이다 |
| [query-analyzer](https://github.com/query-analyzer/query-analyzer) | ★9 | 설정 없이 N+1과 실행 계획을 보여준다고 소개한다 | 작은 초기 프로젝트다 | 실행 계획 연결 수요가 있다는 신호다 |

### APM·DB 모니터링

| 도구 | 현황 | 장점 | 단점·한계 | Scree에 주는 의미 |
| --- | --- | --- | --- | --- |
| [Glowroot](https://github.com/glowroot/glowroot) | ★1362, v0.14.8 | 무료이고 대규모 JVM에서 큰 도움이 됐다는 [사용자 의견](https://news.ycombinator.com/item?id=38102697)이 있다. 사용자 요청으로 [커넥션 누수 감지](https://github.com/glowroot/glowroot/issues/523)가 추가됐다 [원문] | Java 전용이다. 누수 감지는 지원하는 풀 목록에 의존해 이슈에서 표준 JDBC 방식 요구가 나왔다 | DataSource 프록시 방식은 풀 종류에 덜 묶인다 |
| [Pinpoint](https://github.com/pinpoint-apm/pinpoint) | ★13880, v4.0.1 | 코드 수정 없이 붙고 서비스 간 호출을 지도로 본다 | HBase·ZooKeeper·Collector·Web이 필요하고 1.8→2.2 이전에 [직접 만든 스크립트](https://velog.io/@nowniz/Pinpoint)가 필요했다. [HikariCP를 쓰는데 풀 화면이 비었다](https://github.com/pinpoint-apm/pinpoint/issues/6072)는 문의가 해결 확인 없이 닫혔다 [원문] | 설치 부담이 없다는 점은 Scree의 강점이다. 데이터가 비었을 때 이유를 보여줘야 한다 |
| Scouter, WhaTap, 제니퍼 | Scouter ★2179 | 국내 자료와 지원이 많다 [요약][벤더] | 커넥션 점유에 관한 독립 후기를 찾지 못했다 | 판단 보류 |
| [Datadog](https://www.g2.com/products/datadog/reviews) | 상용 | 통합 범위가 넓다 [요약] | 비용과 예측하기 어려운 청구가 가장 자주 나온 불만이다 [요약]. MySQL 설정에 따라 [SQL 원문이 잘려](https://docs.datadoghq.com/database_monitoring/setup_mysql/troubleshooting/) 실행 계획이 빠질 수 있다 [요약] | 무료·로컬은 분명한 장점이다. SQL 잘림은 업계 공통 문제다 |
| [Percona PMM](https://www.g2.com/products/percona-monitoring-and-management-pmm/reviews) | ★1161, v3.12.0 | SQL 분석 화면의 평가가 좋다 [요약] | 규모가 커지면 화면이 느리고, 업그레이드 뒤 느린 SQL이 잘려 보인다는 불만이 있다 [요약] | 이번에 고친 "SQL이 똑같아 보임"과 같은 불만이다 |
| [Sentry N+1](https://docs.sentry.io/product/issues/issue-details/performance-issues/n-one-queries) | 상용·공개 소스 | 임계치를 조절할 수 있다 [요약] | 고정된 6개 병렬 호출을 N+1로 [잘못 판단](https://brandonwie-dev.pages.dev/posts/sentry-n-plus-one-detection)한 사례가 있다 [원문] | 횟수만 세는 N+1 판정의 한계다. Scree도 같은 방식이다 |

## 실제 사용자의 목소리에서 반복된 문제

| 반복된 문제 | 근거 | Scree의 현재 상태 |
| --- | --- | --- |
| 풀은 고갈됐는데 어느 코드가 쥐고 있는지 모른다 | HikariCP 관리자가 [로그 시각만으로 누수 위치를 추정](https://github.com/brettwooldridge/HikariCP/issues/1209)했다. 다른 팀은 [브로커 장애 시각과 맞춰 보고서야](https://dev.to/olga_ermolaeva_f7bd121ab9/part-2-the-spring-transactional-pattern-that-drained-our-hikari-pool-1jdo) 트랜잭션 안의 외부 호출을 찾았다 | 부분 해결. 50ms 이상 Lease만 호출 위치를 남기고, 빌린 곳이 아니라 **반납한 곳**의 위치다 |
| DB는 한가한데 커넥션이 없다 | 외부 API가 느려져 커넥션을 쥔 채 기다린 [사례](https://dev.to/olga_ermolaeva_f7bd121ab9/part-2-the-spring-transactional-pattern-that-drained-our-hikari-pool-1jdo)가 메시지 브로커·Firebase·S3·SMS로 이어졌다 | 부분 해결. HTTP 호출만 관측한다 |
| 풀 종류를 바꾸자 추적이 쉬워졌다 | HikariCP에서 원인을 못 좁히다 DBCP2로 바꾸고 [버려진 커넥션 추적](https://news.ycombinator.com/item?id=44313688)을 장점으로 꼽았다 | 열린 Lease 수는 있지만 빌린 위치가 없다 |
| N+1 경고를 믿기 어렵다 | Sentry 오탐 사례와, 데이터가 적으면 놓치고 고정 5회는 오탐이라는 [BootUI 이슈](https://github.com/jdubois/boot-ui/issues/1715) | 같은 한계가 있다. BootUI와 기본 임계치 5도 같다 |
| 도구 자체가 문제를 만든다 | datasource-micrometer 메모리 급증과 이중 기록, BootUI의 처리량 손실 공개 | IN 1만 개 장애가 여기에 해당한다. 이번에 수정했다 |
| 데이터가 왜 비었는지 모른다 | Pinpoint의 빈 풀 화면 문의 [두](https://github.com/pinpoint-apm/pinpoint/issues/6072) [건](https://github.com/pinpoint-apm/pinpoint/issues/4602) | 캡처 완전성은 표시하지만 계측 누락 이유는 안내하지 않는다 |

## Scree의 장단점

**장점**

- 락을 기다린 Lease와 막은 Lease를 실제 DB 세션 ID로 연결한다.
- 점유 시간을 겹침 없이 나눠 합계가 항상 100%다.
- 드롭·미완료를 숨기지 않고 완전성으로 표시한다.
- 서버 한 개와 SQLite만 쓰므로 설치·비용 부담이 작다.
- 전후 비교와 CI 차단이 같은 데이터로 이어지고, 대기·점유·락 수치로 직접 차단한다.

**단점**

- SQL 실행 위치를 모른다. 호출 위치는 느린 Lease의 반납 지점뿐이다.
- N+1을 횟수로만 판단한다.
- 커넥션 사용 경고는 요청과 같은 스레드에서 빌린 Lease만 요청에 연결한다. 비동기 작업의 커넥션은 빠진다.
- 해결 방향을 거의 제시하지 않는다.
- 독립 사용자가 아직 없어 이 평가도 자체 사용 경험에 기댄다.

## 우선순위별 개선안

작업량은 S(반나절 안팎), M(며칠), L(1주 이상)의 상대 크기다. 사람이 작업할 때의 어림값이며 측정한 값이 아니다.

### P0 · 이번에 끝낸 것

| 개선 | 결과 |
| --- | --- |
| IN 값 1만 개에서 요청 실패 | 정규식 재귀를 없애고, SQL 분석이 실패해도 서비스 SQL은 실행되게 했다 |
| 요청 단위 SQL·N+1 집계 | 개인화 추천이 커넥션당 1.0개, 요청당 38.0개로 보인다 |
| 커밋 뒤 유휴 점유를 OSIV와 분리 | 실제 캡처에서 OSIV 1건 → 0건, 유휴 1건 |
| 긴 SQL 구분 | Fingerprint마다 한 번 최대 16,384자를 남기고 차이를 강조한다 |
| SQL 시간 막대 | 막대가 실제 비율로 표시된다 |

### P1 · 1·2·3·6번 완료, 4·5번 남음

| 순위 | 개선 | 이유 | 작업량 | 완료 기준 |
| --- | --- | --- | --- | --- |
| 1 (완료) | **측정 실패 격리 전수 점검과 자체 진단** | 500 장애의 근본 대책. 당시에는 분석 실패를 조용히 넘겨 사용자가 몰랐다 | M | 모든 측정 지점에 오류를 주입해도 앱 SQL이 성공하고, 실패 횟수가 화면에 보인다 |
| 2 (완료) | **요청당 커넥션 반복 획득 경고** | 실제 서비스에서 요청당 38번 빌렸지만 신호가 없었다. BootUI에는 비슷한 신호가 있다 | S | 라우트별 `요청당 Lease`가 임계치를 넘으면 개요에 표시된다 |
| 3 (완료) | **한 요청의 동시 커넥션 감지** | `REQUIRES_NEW`처럼 겹쳐 빌리면 풀이 스스로 막힐 수 있다 | S | 요청별 최대 동시 Lease 수와 풀 크기를 함께 보여준다 |
| 4 | **빌린 위치와 SQL 실행 위치** | 가장 자주 나온 "누가 쥐고 있나"에 대한 답 | M | N+1 SQL과 열린 Lease에 코드 위치가 나오고, 추가 비용을 측정해 공개한다 |
| 5 | **N+1 확신도 구분** | 고정 횟수 호출의 오탐이 두 도구에서 확인됐다 | M | 데이터 수에 따라 늘어나는 반복과 고정 반복을 나눠 표시한다 |
| 6 (완료) | **트랜잭션 안의 외부 호출 경고** | 데이터는 이미 있으나 비중 10% 이상일 때만 보였다 | S | 호출 대상, 점유 시간, 해당 Lease를 바로 연다 |

### P2 · 그다음

| 개선 | 이유 | 작업량 |
| --- | --- | --- |
| IN 목록 크기 구간 기록 | 이번 장애처럼 값이 많은 IN을 찾는다. 값은 남기지 않고 개수 구간만 남긴다 | S |
| 이중 계측·계측 누락 진단 | 비어 있거나 두 번 기록된 데이터의 이유를 알린다 | S |
| 파일 하나짜리 HTML 보고서 | 서버 없이 팀에 공유한다 | M |
| JUnit 확장 | `@ScreeBudget(maxSqlPerRequest = 5)`처럼 테스트에서 막는다 | M |
| 풀 크기 모의 계산 | 기록된 획득·점유로 풀 크기별 대기를 추정한다. 추정임을 표시해야 한다 | M |
| 신호별 해결 안내 | 규칙 기반 설명과 확인 방법을 붙인다 | S |
| 반복 측정 비교 | 한 번의 전후 비교는 편차에 약하다. 여러 회차의 중앙값과 범위를 비교한다 | M |
| README 화면 갱신 | 현재 화면 사진은 이번 변경 전 것이다 | S |

## 확장안 전체 목록

P1·P2에 넣지 않은 후보까지 모두 적었다. 작업량 기준은 위와 같다. **결정 필요**는 현재 [SPEC](../development/SPEC.md)의 제외 범위를 바꾸거나 비용·보안 판단이 따르는 항목이다.

| 분야 | 확장안 | 기대 효과 | 작업량 | 비고 |
| --- | --- | --- | --- | --- |
| 원인 분석 | 메시지 브로커·gRPC·S3·Redis 호출 관측 | HTTP 밖의 외부 대기도 원인으로 드러난다 | M | |
| 원인 분석 | `EXPLAIN` 연결 | 느린 SQL의 실행 계획을 같은 화면에서 본다 | M | 결정 필요: 대상 DB에 추가 쿼리를 보낸다 |
| 원인 분석 | ResultSet 읽은 행 수·시간 | 많이 읽고 적게 쓰는 SQL을 찾고 N+1 판정에도 쓴다 | M | 행마다 비용이 들어 먼저 측정해야 한다 |
| 원인 분석 | 배치되지 않은 반복 INSERT/UPDATE 감지 | 쓰기 병목을 찾는다 | S | |
| 원인 분석 | GC·CPU·스레드 상태 겹쳐 보기 | `비-JDBC 잔여`를 더 나눈다 | M | JFR 활용 |
| 원인 분석 | 데드락 직후 상세 수집 | 폴링 사이에 끝난 데드락을 보완한다 | M | DB 권한 필요 |
| 원인 분석 | 커밋 뒤 외부 호출을 쥔 구간 분리 | 현재는 유휴로 세지 않는다 | S | |
| 화면 | 요청 단위 폭포 화면 | 한 요청의 여러 Lease와 SQL을 한 줄기로 본다 | M | |
| 화면 | SQL 정렬 보기와 두 SQL 직접 비교 | 긴 SQL을 읽기 쉽다 | S | |
| 화면 | 문제 목록 우선순위 화면 | 무엇부터 고칠지 영향 시간순으로 본다 | M | |
| 화면 | 북마크·메모 | 분석 근거를 캡처에 남긴다 | S | |
| 비교·CI | GitHub Action과 PR 댓글 | 설정 몇 줄로 회귀를 막는다 | S | 게시 권한 필요 |
| 비교·CI | 라우트·SQL별 예산 파일 | 전체 평균에 묻히는 회귀를 막는다 | M | |
| 비교·CI | JUnit XML·SARIF 출력 | CI 화면에 바로 표시한다 | S | |
| 비교·CI | k6·Gatling 결과 연결 | 응답 시간과 점유 원인을 함께 본다 | M | |
| 연동 | OpenTelemetry trace ID 연결 | 다른 도구의 추적과 이어 본다 | M | |
| 연동 | MCP 서버 | AI 코딩 도구가 캡처를 조회한다. JProfiler·BootUI가 이미 제공한다 | M | 결정 필요: 자동 진단이 아니라 조회 전용으로 제한할지 |
| 연동 | IntelliJ 플러그인 | 결과에서 코드로 이동한다 | L | 호출 위치(P1-4)가 먼저다 |
| 연동 | Micrometer 지표 내보내기 | 기존 대시보드에서 본다 | S | |
| 지원 범위 | MariaDB·Oracle·SQL Server 락 | 사용할 수 있는 팀이 늘어난다 | L | DB별 실제 검증 필요 |
| 지원 범위 | Druid·DBCP2·Tomcat JDBC 검증 | 프록시 방식이라 가능성이 있으나 확인하지 않았다 | S | |
| 지원 범위 | 가상 스레드 검증 | 요청·커넥션 연결이 유지되는지 확인한다 | M | |
| 지원 범위 | `@Async`·코루틴 컨텍스트 전파 | 다른 스레드로 넘어간 SQL도 요청에 묶는다 | L | 결정 필요: 현재 제외 범위 |
| 지원 범위 | R2DBC·WebFlux | 비동기 앱을 지원한다 | L | 결정 필요: 현재 제외 범위 |
| 지원 범위 | Quarkus·Micronaut | Spring 밖으로 넓힌다 | L | |
| 지원 범위 | 여러 인스턴스 캡처 합치기 | 전체 풀 합계와 DB 최대 연결 수를 본다 | L | 시계 차이 처리 필요 |
| 운영 | 문제 발생 시 자동 캡처 | 대기 급증 때 짧게 기록한다 | M | 결정 필요: 상시 운영은 현재 제외 범위 |
| 운영 | 표본 수집 모드 | 높은 부하에서 비용을 줄인다 | M | N+1·합계 정확도가 달라진다 |
| 운영 | 캡처 보관 기한·용량 제한 | 로컬 디스크를 지킨다 | S | 자동 삭제 전 확인 필요 |
| 보안·공유 | 공유용 익명화 내보내기 | 테이블·라우트 이름까지 가린다 | M | |
| 배포 | Maven Central·Homebrew·Docker 이미지 | 처음 쓰는 사람이 바로 설치한다 | M | 결정 필요: 공개 배포 |

## 하지 않는 편이 좋은 것

- **범용 APM으로 넓히기.** Pinpoint와 Datadog가 이미 차지했고 저장소·운영 부담이 따라온다. 설치가 가볍다는 장점을 잃는다.
- **바인딩 값 저장.** 문제 재현은 쉬워지지만 개인정보를 남기지 않는다는 약속을 깬다.
- **BootUI의 점검 항목 수 따라가기.** 넓이로는 이기기 어렵다. 부하 중 락 원인과 시간 분해를 깊게 만드는 편이 낫다.

## 추천 순서

P1의 1·2·3·6번은 끝냈다. 다음으로 4번을 하고, 그 결과를 이용해 5번을 한다. 그 뒤 BootUI와 같은 앱·같은 부하에서 결과와 비용을 직접 비교해야 위 차별점이 실제로 유효한지 확인할 수 있다.
