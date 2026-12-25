# 개발 상태

**현재** Phase 0~6 전체 로드맵 + Hardening 1~4 + UI/UX 전면 개편 + 고도화 Track A~D 및 실서비스 README 개편 완료 (`main` 최신 커밋 기준 전 모듈 Linux/Windows CI 통과)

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

재현 명령은 [기본 검증](slices/00-harness.md#기본-검증)을 참조한다.

## 인계

Phase 0~6 로드맵, Hardening 4, UI/UX 개편, 그리고 고도화 Track A~D까지 모두 구현·검증 완료되어 `main`에 반영되었다.

1. `experiments/pawcycle-integration.md` 절차에 따라 실제 `pawcycle-commerce` 로컬 k6 부하 테스트에 부착해 실서비스 Before-After 리포트 채집
2. Phase 0~6 완결 해설 글(`docs/guides/phase-00~06*.md`) 기반 기술 블로그 발행 및 Maven Central 정식 배포(선택)
