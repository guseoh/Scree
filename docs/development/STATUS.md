# 개발 상태

**현재** Phase 0~6 전체 로드맵 + Hardening 1~4 + UI/UX 전면 개편 + 고도화 Track A~D 및 실서비스 README 개편 + 실서비스 결함 수정·측정 실패 격리·커넥션 사용 경고 완료 (`main` 최신 커밋 기준 전 모듈 Linux/Windows CI 통과)

| Phase | 목표 | 개발 | 검증 | 해설 글 (`docs/guides/`) |
| --- | --- | --- | --- | --- |
| **Phase 0 · 전체 설계 확정** | 아키텍처·ERD/SQLite DDL·API/WS·UI 최종 확정 및 ADR 0003/0004 | VERIFIED | PASSED · 기반 빌드/CI 및 설계 정합성 검토 | [phase-00-architecture-and-design.md](../guides/phase-00-architecture-and-design.md) |
| **Phase 1 · Capture 코어 & 실시간 제어** | 기존 [Slice 1](slices/01-lease-capture.md) 기반 위에 `scree-core` + Lock-Free Hot Path + SQL Fingerprint + Start/Stop + 배치 flush 고도화 | VERIFIED | PASSED · 로컬 빌드·단위 15건 및 원격 CI(MySQL 8.4.9 통합 5건 포함) | [phase-01-jdbc-capture-and-lockfree.md](../guides/phase-01-jdbc-capture-and-lockfree.md) |
| **Phase 2 · Ingest · SQLite WAL · Analyzer** | `JsonlTailIngester`, SQLite WAL 스키마/인덱스, 배타적 시간 분해, SQL/N+1, Compare | VERIFIED | PASSED · 로컬 빌드·단위/E2E 26건 및 원격 CI(MySQL 8.4.9 통합 포함) | [phase-02-storage-and-attribution.md](../guides/phase-02-storage-and-attribution.md) |
| **Phase 3 · MySQL 락 폴링 & 상관관계** | Performance Schema 폴러, Blocker/Waiter ↔ Lease 매핑 | VERIFIED | PASSED · 로컬 빌드·단위 28건 및 원격 CI(MySQL 8.4.9 통합 8건 포함) | [phase-03-mysql-lock-correlation.md](../guides/phase-03-mysql-lock-correlation.md) |
| **Phase 4 · WebSocket & 웹 UI (확대 MVP 완성)** | `scree-server` REST+WS Live Tick + `scree-ui` 6개 핵심 화면 + Live Mode | VERIFIED | PASSED · 로컬 Java 31건 + UI Vitest 5건/빌드 + 원격 CI(MySQL 8.4.9 통합 포함) | [phase-04-realtime-streaming-and-ui.md](../guides/phase-04-realtime-streaming-and-ui.md) |
| **Phase 5 · Starter & JPA/OSIV** | `scree-spring-boot-starter`, `JpaTransactionManager`/Hibernate/OSIV 검증 | VERIFIED | PASSED · 로컬 48건 및 원격 CI(MySQL 8.4.9 통합 10건 포함) | [phase-05-spring-starter-and-osiv.md](../guides/phase-05-spring-starter-and-osiv.md) |
| **Phase 6 · 실험 · 벤치마크 · 실전 적용** | 병목 실험, 자체 오버헤드 실측, PawCycle 부착 | VERIFIED | PASSED · 로컬 50건 + 벤치마크·실험 및 원격 CI(MySQL 8.4.9 통합 13건 포함) | [phase-06-experiments-and-benchmark.md](../guides/phase-06-experiments-and-benchmark.md) |
| **Hardening 4 & UX 개편 (PR #14~#18)** | Apache-2.0 라이선스, 루프백 CSRF/보안 강화, SQLite Perfetto/스트리밍 finalize, 독립 CLI 배포판, 한국어 기본 + True Black 모노크롬 다크/라이트 UI + 1클릭 데모 | VERIFIED | PASSED · Linux(MySQL 8.4.9 통합 포함) · Windows CI 통과 | — |
| **고도화 Track A~D (PR #19~#24)** | 외부 HTTP I/O·슬로우 Lease Call-Site·Root Blocker/데드락, CLI `analyze`/`compare`/`check` CI 게이트·Markdown·JSONL 임포트, PostgreSQL·멀티 DataSource, 타임라인 미니맵·단축키·100k 스케일 테스트·JMH 1.37 하네스, `stack-diagram` & 스크린샷 기반 README 개편 | VERIFIED | PASSED · UI Vitest 12건 + 100k 이벤트 스케일 + JMH 1.37 실측(`IDLE ~0.00 µs`) + Linux/Windows CI 통과 | — |
| **실서비스 적용 결함 5건 + 경쟁 조사** | 대량 IN 요청 실패, 요청 단위 SQL·N+1, 커밋 후 유휴 분리, 긴 SQL 구분, SQL 시간 막대. [경쟁·후기 조사와 개선안](../research/2026-12-competitor-and-user-review.md) | VERIFIED | PASSED · 로컬 79건 및 원격 CI(MySQL 8.4 통합 포함) · [PR #26](https://github.com/guseoh/Scree/pull/26) | — |
| **측정 실패 격리 + 커넥션 사용 경고 3종** | 측정 오류가 앱에 전달되지 않게 격리하고 횟수 표시, 반복 획득·동시 점유·트랜잭션 안 외부 호출 경고(UI·API·Markdown·Compare·CI) | VERIFIED | PASSED · 로컬 79건 및 원격 CI(MySQL 8.4 통합 포함) · [PR #26](https://github.com/guseoh/Scree/pull/26) | — |

개발 상태는 `TODO`, `IN_PROGRESS`, `IMPLEMENTED`, `VERIFIED`, `BLOCKED`를 사용한다. 검증 항목은 `NOT_RUN`, `PASSED`, `FAILED`, `BLOCKED`를 사용한다.

## 기준과 결정

- `main` 기준 커밋은 PR #2 병합 커밋 [`4fb099f`](https://github.com/guseoh/Scree/commit/4fb099f)다.
- [ADR 0001](../decisions/0001-baseline-stack.md)은 JDK 25, Gradle 9.5.1, Spring Boot 4.1.0 기준과 직접 JDBC 래퍼 선택 근거를 기록한다.
- [ADR 0002](../decisions/0002-lease-observation.md)는 Slice 1 JDBC Lease 관측, 무왕복 `JdbcConnection.getId()` 조회, 캡처 종료 결정을 기록한다.
- [ADR 0003](../decisions/0003-expanded-mvp-web-ui.md)은 로컬 독립 실행형 웹 UI(`scree-server` + React/TypeScript/Vite `scree-ui`)와 확대 MVP 6대 기능 채택 근거를 기록한다.
- [ADR 0004](../decisions/0004-realtime-streaming-and-sqlite-wal.md)는 `scree-server` 단독 소유 **내장 SQLite (WAL 모드)**와 **2단계 실시간 스트리밍(`events.jsonl` 배치 flush → 실시간 Tail → SQLite 배치 적재 + 250~500ms WebSocket `LIVE_TICK`)** 채택 근거를 기록한다.
- Phase 0 상세 설계 정본: [시스템 설계](../design/system-design.md), [ERD 및 데이터 모델](../design/erd-and-data-model.md), [API 및 WS 계약](../design/api-contract.md), [웹 UI/UX 설계](../design/ui-ux-design.md).
- Phase 0 완결 해설 글: [phase-00-architecture-and-design.md](../guides/phase-00-architecture-and-design.md).
- 작업 방식은 [AGENTS.md](../../AGENTS.md)에 따라 **Phase별 설계 확정 → 구현·실측 → 완결된 설명 글 작성** 순으로 진행한다.
- 초기 브랜드는 조정 가능한 시안이다. 라이선스는 [Apache License 2.0](../../LICENSE)으로 확정했다.

## 검증 근거

| 항목 | 상태 | 증거 |
| --- | --- | --- |
| Windows PowerShell Wrapper | PASSED | `Get-FileHash -Algorithm SHA256 gradle/wrapper/gradle-wrapper.jar`가 [공식 JAR 체크섬](https://gradle.org/release-checksums/)과 일치했다. `.\gradlew.bat --version`은 Gradle 9.5.1, Launcher JVM 21.0.12를 출력했다. |
| Windows PowerShell 기본 빌드 | PASSED | `.\gradlew.bat --no-daemon build`가 `Java compiler toolchain: 25`와 `BUILD SUCCESSFUL`을 출력했다. |
| Linux/Windows Foundation CI | PASSED | [CI 48748365320](https://github.com/guseoh/Scree/actions/runs/48748365320) 성공. |
| 초기 Slice 1 단위·통합 검증 (PR #2) | PASSED | [PR #2](https://github.com/guseoh/Scree/pull/2) · [CI 48753648933](https://github.com/guseoh/Scree/actions/runs/48753648933) (Linux MySQL 8.4.9 통합 포함, Windows 빌드 성공). [검증 결과](../../results/slice-01.md) |
| Phase 0 문서·설계·해설 글 정합성 검토 | PASSED | `AGENTS`, `SPEC`, `architecture`, `ROADMAP`, `ADR 0001~0004`, `docs/design/*`, `docs/guides/phase-00-architecture-and-design.md` 간 링크 및 계약 정합성 확인. |
| Phase 1 고도화 로컬 빌드·단위 테스트 | PASSED | `.\gradlew.bat --no-daemon build :testbed:compileIntegrationTestJava` 성공 (`:core:test` 5건, `:capture:test` 10건, 통합 테스트 컴파일 통과). [검증 결과](../../results/phase-01.md) |
| Phase 1 고도화 MySQL 8.4.9 통합·원격 CI | PASSED | [CI 51687788128](https://github.com/guseoh/Scree/actions/runs/51687788128) — `ubuntu-latest`(MySQL 8.4.9 통합 5건, 1m23s) · `windows-latest`(1m11s) 통과. 로컬 Docker 미기동으로 로컬 통합 테스트는 `NOT_RUN`. |
| Phase 2 로컬 빌드·단위/E2E 테스트 | PASSED | `.\gradlew.bat --no-daemon build :testbed:compileIntegrationTestJava` 성공 (`:analyzer:test` 7건, `:server:test` 4건, 기존 `:core:test` 5건 · `:capture:test` 10건 포함 총 26건 통과). [검증 결과](../../results/phase-02.md) |
| Phase 2 원격 CI | PASSED | [CI 51690699182](https://github.com/guseoh/Scree/actions/runs/51690699182) — `ubuntu-latest`(1m23s, MySQL 8.4.9 통합 포함) · `windows-latest`(1m17s) 통과. |
| Phase 3 로컬 빌드·단위 테스트 | PASSED | `.\gradlew.bat --no-daemon build :testbed:compileIntegrationTestJava` 성공 (총 28건 통과: `:core:test` 5, `:capture:test` 11, `:analyzer:test` 8, `:server:test` 4). [검증 결과](../../results/phase-03.md) |
| Phase 3 원격 CI (MySQL 8.4.9 락 경합 8건 포함) | PASSED | [CI 51693464335](https://github.com/guseoh/Scree/actions/runs/51693464335) — `ubuntu-latest`(1m32s) · `windows-latest`(1m13s) 통과. |
| Phase 4 로컬 풀스택 빌드·테스트 | PASSED | `:server:test` 7건(REST 15종 + WS `SNAPSHOT`/`LIVE_TICK`/`ALERT`/`RESYNC`/`CAPTURE_COMPLETED` + 백프레셔 포함, 총 Java 31건) 및 `ui/` `tsc --noEmit` · Vitest 5건 · Vite 빌드 통과. [검증 결과](../../results/phase-04.md) |
| Phase 4 원격 CI (UI + MySQL 8.4.9 통합 포함) | PASSED | [CI 51721860877](https://github.com/guseoh/Scree/actions/runs/51721860877) — `ubuntu-latest`(1m33s) · `windows-latest`(1m46s) 통과. |
| Phase 5 로컬 풀스택 빌드·단위/H2 OSIV 테스트 | PASSED | `.\gradlew.bat --no-daemon build :testbed:compileIntegrationTestJava` (`BUILD SUCCESSFUL in 1m 9s`, Java 총 48건: core 7, capture 16, analyzer 10, server 7, starter 8). 로컬 Docker 미기동으로 실제 MySQL 8.4.9 통합 테스트는 원격 CI에서 검증. [검증 결과](../../results/phase-05.md) |
| Phase 5 원격 CI (UI + Starter + MySQL 8.4.9 통합 10건 포함) | PASSED | [CI 51745707749](https://github.com/guseoh/Scree/actions/runs/51745707749) — `ubuntu-latest`(2m 8s, MySQL 8.4.9 OSIV/Flush/N+1/`REQUIRES_NEW` 10건 포함) · `windows-latest`(2m 16s) 통과. |
| Phase 6 로컬 벤치마크·병목 실험·로컬 배포 | PASSED | `.\gradlew.bat --no-daemon publishToMavenLocal build :testbed:compileIntegrationTestJava` (`BUILD SUCCESSFUL in 1m 13s`, Java 총 50건 + `ScreeOverheadBenchmarkTest` 자체 오버헤드 & 4대 병목 Before-After 실측 + 3개 아티팩트 로컬 Maven 배포). [검증 결과](../../results/phase-06.md) |
| Phase 6 원격 CI (UI + 벤치마크 + MySQL 8.4.9 통합 13건 포함) | PASSED | [CI 51758586396](https://github.com/guseoh/Scree/actions/runs/51758586396) — `ubuntu-latest`(1m 51s, `TestbedMysqlTest` 10건 + `Phase6MysqlExperimentsTest` 3건 포함) · `windows-latest`(2m 10s) 통과. |
| 실서비스 결함 5건 로컬 빌드·단위 테스트 (2026-12-27) | PASSED | `.\gradlew.bat --no-daemon --offline --parallel --continue build :testbed:compileIntegrationTestJava` 성공 (Java 71건: analyzer 15, capture 21, core 9, server 15, starter 11). `ui/`에서 `npx vitest run` 17건, `npm run build` 통과. |
| 실서비스 결함 5건 로컬 MySQL 통합 테스트 | PASSED | `.\gradlew.bat --no-daemon --offline :testbed:integrationTest` 성공 (13건, 1m 30s). |
| 실서비스 캡처 재분석 | PASSED | 실제 부하 캡처 2건의 복사본을 새 CLI·서버로 분석. 개인화 추천은 요청당 Lease 38.0, Lease당 SQL 1.0, **요청당 SQL 38.0**. 같은 SQL의 요청당 반복은 임계치 5 미만이라 N+1 의심은 0건 유지. 개선 후 캡처의 OSIV는 1건에서 0건이 되고 커밋 후 유휴 1건으로 분류됐다. |
| SQL 화면 브라우저 확인 | PASSED | 시간 막대가 80/52/49px로 비율대로 표시. 예전 캡처는 SQL이 512자에서 이미 잘려 112건 중 101종만 문장으로 구분되므로 Fingerprint와 안내를 표시한다. 뒷부분을 채운 **합성 캡처**에서는 112건이 모두 다르게 보였다. |
| 측정 실패 격리·커넥션 경고 로컬 빌드 (2026-12-27) | PASSED | `.\gradlew.bat --no-daemon --offline --parallel --continue build :testbed:compileIntegrationTestJava` 성공 (Java 79건: analyzer 18, capture 24, core 9, server 17, starter 11). `ui/`에서 `npx vitest run` 17건, `npm run build` 통과. |
| 측정 실패 격리·커넥션 경고 로컬 MySQL 통합 테스트 | PASSED | `.\gradlew.bat --no-daemon --offline :testbed:integrationTest` 성공 (13건, 55s). |
| 측정 오류 전수 주입 | PASSED | `MeasurementFaultIsolationTest`: 요청 1건(중첩 트랜잭션·SQL 실패·획득 실패·외부 호출 포함)이 측정 코드에 진입하는 모든 순번에 오류 3종을 하나씩 주입. 앱 결과·예외·커넥션 반납이 그대로이고 실패가 1건으로 집계됐다. 격리 `catch` 8곳을 하나씩 제거하면 모두 테스트가 실패하는 것도 확인했다. 락 폴러와 Starter 자동 등록의 격리는 이 테스트 범위 밖이다. |
| 외부 호출 저장 결함 | PASSED | Lease 2개를 쥔 채 외부 호출을 하면 `jdbc_operations` 기본 키가 충돌해 캡처 저장이 실패했다. 실패 테스트로 재현한 뒤 키에 `lease_id`를 추가했다. 예전 키의 실제 DB 복사본은 9,038행을 유지한 채 변환되고 `integrity_check`가 `ok`였다. |
| 커넥션 경고 실제 캡처 확인 | PASSED | 실제 부하 캡처 2건에서 개인화 추천 라우트만 반복 획득으로 표시(요청 5건, 요청당 38번). 동시 점유와 측정 실패 표시는 **합성 캡처**, 트랜잭션 안 외부 호출은 데모·합성 캡처로 브라우저에서 확인. |
| 자체 오버헤드 전후 비교 | PASSED | JMH `-wi 2 -i 5 -f 2 -w 1 -r 1`, 커밋 `f31518a` → 이번 변경. IDLE 1.357 ± 0.044 → 1.408 ± 0.252 µs, CAPTURING(NORMALIZED) 14.231 ± 3.134 → 12.882 ± 2.764 µs, 원본 Hikari 1.415 ± 0.127 → 1.255 ± 0.060 µs. 차이가 오차 범위 안이라 비용 변화는 확인되지 않았다. 다른 컨테이너가 실행 중인 PC에서 측정했다. |
| 실서비스 결함·측정 실패 격리·커넥션 경고 원격 CI | PASSED | [CI 52065863811](https://github.com/guseoh/Scree/actions/runs/52065863811) — `ubuntu-latest`(2m 43s, MySQL 8.4 통합 포함) · `windows-latest`(2m 6s) 통과. 검증한 커밋 `526e99d`와 병합 커밋 `83fb154`의 파일 내용은 같다. |
| 미검증 | NOT_RUN | IN 값 1만 개를 실제 서비스에 다시 보내는 재현(단위 테스트로만 확인). 새 코드로 실서비스를 다시 캡처한 전체 SQL 표시와 동시 점유·외부 호출 경고. |

재현 명령은 [기본 검증](slices/00-harness.md#기본-검증)을 참조한다.

- 개선 2단계 · 풀별 포화도와 대기 구간의 점유자 분석 · PASSED · `gradlew --offline :starter:test --tests "*MultiDataSourceStarterTest" :server:test --tests "*SqliteCaptureStoreTest"` 및 UI `npm run typecheck`, `npm test` 통과. 완료된 캡처에서 각 풀의 피크와 P95, 실패 우선 상위 10건의 겹친 점유자를 표시한다. 과거 멀티 풀의 용량은 추정하지 않는다. 로컬 Docker 미기동으로 MySQL 검증은 PR CI에서 실행. 학습 확인 대기.

- 개선 3단계 · 요청 단위 타임라인과 선택적 획득·SQL 호출 위치 · PASSED · `gradlew --offline :capture:test :analyzer:test :server:test` 및 UI `npm run typecheck`, `npm test` 통과. Lease 상세에서 같은 요청의 대기·점유·TX·작업을 시간순으로 연결한다. 대상 JVM의 `-Dscree.callSites=true`로 획득과 실행 위치를 추가 수집한다. 로컬 Docker 미기동으로 MySQL 검증은 PR CI에서 실행. 학습 확인 대기.

- 개선 4단계 · N+1 조회 후보와 반복 쓰기 분리 및 입력 크기 비교 · PASSED · `gradlew --offline :analyzer:test :server:test`, UI `npm run typecheck`, `npm test` 통과. SQL 종류가 SELECT인 반복만 N+1에 반영한다. 반복 쓰기 탭과 세 규모 이상을 비교하는 `scree patterns` 명령을 제공한다. 로컬 Docker 미기동으로 MySQL 검증은 PR CI에서 실행. 학습 확인 대기.

- 개선 5단계 · 부하량을 반영한 SQL 비교와 k6 실행 예산 검사 · PASSED · `gradlew --offline :analyzer:test :server:test`, UI `npm run typecheck`, `npm test` 통과. SQL 실행당 시간과 전체 요청당 호출 빈도를 비교합니다. load-check는 k6 요약과 Scree 캡처 쌍에서 반복 실행 중앙값을 검사합니다. 로컬 Docker 미기동으로 MySQL 검증은 PR CI에서 실행. 학습 확인 대기.

- 개선 6단계 · 커서 진행과 외부 I/O 계측 및 JFR 시간축 연동 · PASSED · `gradlew --offline :analyzer:test --tests "*RuntimeClockTest" :server:test --tests "*ScreeServerMainTest" :starter:compileTestJava` 통과. runtime CLI, 선택형 ResultSet.next 계측, 동기 외부 I/O 래퍼를 추가했습니다. 로컬 RuntimeEvidenceTest에서 JFR 대기 겹침이 UTC 및 시작점 보정으로 검출되지 않아 양 끝점 보정으로 변경했습니다. 로컬 재시도 제한에 따라 변경 후 통합 결과는 양 OS의 CI에서 확인합니다. 로컬 Docker 미기동으로 MySQL 검증은 PR CI에서 실행. 학습 확인 대기.

- 개선 후속 검증 · 2026-12-30 · [실측 결과](../../results/improvement-k6-browser.md) · k6 600/600, 이벤트 18,600건 유실 0, JDK 25 `scree load-check` 종료 0. 내장 브라우저에서 연결·개요·요청 흐름·SQL·비교 확인. 로컬 MySQL 8.0.42 단기 부하 기준. 학습 확인 대기.

- 지속 부하 및 처리량 검증 · 2026-12-30 · [실측 결과](../../results/improvement-k6-capacity.md) · k6 2.4.0, MySQL 8.0.42, 160건/초 20분 192,000건 성공. 1~64 VU 및 250·320건/초 비교에서 풀 1개 기준 획득 타임아웃 17건 확인. 풀 4개와 Fetch Join 비교, 캡처 비용 분석 및 예외 경로 HTTP 상태 불일치 기록. 학습 확인 대기.

- HTTP 상태 및 계측 비용 개선 · [재측정 결과](../../results/improvement-http-overhead.md) · 오류 디스패치와 비동기 완료 시점의 상태 기록, JSON 생성기 재사용 및 선택적 호출 위치 수집. `gradlew --offline :core:test :capture:test :analyzer:test :starter:test --tests "*HttpStatusTest" --tests "*RuntimeEvidenceTest" --tests "*ScreeAutoConfigurationTest" :testbed:bootJar` 통과. k6 HTTP 500 응답 470건 일치, 이벤트 유실 0건. 호스트 부하 편차로 처리량 개선폭은 미확정. 학습 확인 대기.

### P0 진단 정확도 수정 (2026-12-29 · 로컬 작업 트리)

- 구현 완료. 라우트 대기 P95는 요청에 연결된 실패 시도까지 포함한다. 락 순환 후보와 최상위 차단자는 성공한 표본별로 판정한 뒤 중복을 제거한다. 전체 그래프에는 누적 관측 관계를 유지한다.
- `scree check --require-complete`는 지정한 검사에 필요한 표본이 없거나 SQL 지문이 누락되면 위반 사유와 함께 종료 코드 1을 반환한다. 엄격한 SQL·락 검사에는 `CiGateEvaluator.evaluate(AnalyzedCapture, Thresholds)`를 사용한다. 개요만 전달하면 수집 근거를 검증할 수 없다.
- 검증 통과. `.\gradlew.bat --offline --no-daemon --console=plain :server:test --tests "*SqliteCaptureStoreTest"` 후 `.\gradlew.bat --offline --no-daemon --console=plain :analyzer:test :server:test` 실행. 분석기 21건, 서버 18건 통과, 건너뜀 0건. `npm --prefix ui run typecheck`와 `npm --prefix ui test` 17건 통과.
- 실제 DB의 계측 경계에는 변경이 없어 합성 이벤트와 SQLite·CLI 회귀 테스트로 검증했다. 실제 MySQL·PostgreSQL 부하, 브라우저 수동 확인과 원격 CI는 실행하지 않았다. 학습 상태는 기존 기록을 유지한다.

## 인계

Phase 0~6 로드맵, Hardening 4, UI/UX 개편, 그리고 고도화 Track A~D까지 모두 구현·검증 완료되어 `main`에 반영되었다.

실서비스 적용에서 찾은 결함 5건은 작업 트리에 구현돼 있고 아직 커밋하지 않았다. 다음 작업 후보와 순서는 [경쟁·후기 조사와 개선안](../research/2026-12-competitor-and-user-review.md)의 P1을 따른다.

- OSIV 판정이 좁아졌다. `--max-osiv 0`만 쓰던 CI는 커밋 후 유휴 점유를 더는 막지 않으므로, 필요하면 `--max-post-tx-idle`을 함께 쓴다.
- 이미 저장된 캡처의 OSIV·유휴 값은 다시 색인(Reindex)해야 새 기준으로 바뀐다. 요청 단위 N+1은 다시 색인하지 않아도 계산된다.

1. `experiments/pawcycle-integration.md` 절차에 따라 실제 `pawcycle-commerce` 로컬 k6 부하 테스트에 부착해 실서비스 Before-After 리포트 채집
2. Phase 0~6 완결 해설 글(`docs/guides/phase-00~06*.md`) 기반 기술 블로그 발행 및 Maven Central 정식 배포(선택)
