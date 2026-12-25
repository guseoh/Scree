# Phase 4 검증 결과 · 실시간 WebSocket(`LIVE_TICK`) & `scree-ui` 웹 UI (확대 MVP)

## 환경 및 범위

- 기준 커밋: `7c13d23` (`main`, Phase 3 병합 후)
- 작업 브랜치: `feat/phase-4-web-server-and-ui`
- 로컬 환경: Windows PowerShell 5.1, OpenJDK Temurin 25.0.4.1, Gradle 9.5.1, Spring Boot 4.1.0 BOM, Node `v22.17.1`, npm `10.9.2`
- 구현 범위:
  - `server` 스토어 보강: `TimelineLeaseView.txEndOffsetNanos`(OSIV 마커용), `LeaseDetailView.transaction`(`TransactionSummary`) 추가
  - `server` 실시간 스트리밍(`stream/`): `LiveModels`, `LiveStreamHub`(연결별 32프레임 유한 큐 + Java 25 가상 스레드 백프레셔, `LIVE_TICK` 우선 제거 및 제어 프레임 보존), `LiveTickAggregator`(300ms 집계, `TemporalAttributionEngine` 슬라이스 재사용, `EVENT_DROPPED`/`LOCK_SPIKE`/`N_PLUS_ONE_DETECTED` 알림, 단조 `seq`, `RESYNC` 스냅샷), `LiveCaptureWebSocketEndpoint`
  - `server` HTTP/REST/프록시/CLI: `TargetControlClient`(루프백 전용 URL 검증), `LiveCaptureManager`(기동 시 완료 캡처 자동 색인 + 동적 Tail/Aggregator 연결), `ScreeApiServlet`(`docs/design/api-contract.md` §2.1~2.8 REST 엔드포인트 15종 + 표준 오류 JSON), `StaticUiServlet`(SPA 히스토리 폴백 + `static/` 번들 서빙), `ScreeServer`(Embedded Tomcat 11 + `WsSci`), `ScreeServerMain` + `:server:runServer` Gradle 태스크
  - `ui/` (`scree-ui`): React 19 + TypeScript + Vite 6 + TanStack Query + React Router 기반 6개 핵심 화면(`Capture`, `Overview`, `Timeline` Canvas 2D, `Lock Graph`, `SQL Hotspot`, `Compare`), `GlobalTopBar`, `SidebarNav`, `LiveKpiStrip`, `InspectorDrawer`(리사이즈 가능), `useLiveCaptureStream` + `liveRingBuffer`(최대 1,500 Lease, `seq` 갭 `RESYNC`, 지수 백오프 재연결), Dark/Light 시맨틱 컬러 토큰
  - CI(`.github/workflows/ci.yml`): Node 22 `npm ci && npm run typecheck && npm test && npm run build` 단계를 Gradle 빌드 전에 추가해 Linux/Windows CI 모두 `ui/dist` 포함 전체 풀스택 검증

## 검증 결과

### 로컬 백엔드 빌드 및 단위/통합 테스트
- `.\gradlew.bat --no-daemon build :testbed:compileIntegrationTestJava` — **`BUILD SUCCESSFUL`** (44s, `:server:processResources`로 `ui/dist`를 `static/`에 번들링 포함):
  - `:server:test` **7건 통과** 확인 (`LiveTickAggregatorTest` 2건, `ScreeServerIntegrationTest` 1건 — REST 15종 + WebSocket `SNAPSHOT`/`LIVE_TICK`/`ALERT`/`RESYNC`/`CAPTURE_COMPLETED` + `400/404/409/502` 오류 계약, 기존 `JsonlTailIngesterTest` 2건, `SqliteCaptureStoreTest` 2건)
  - `:core:test` 5건, `:capture:test` 11건, `:analyzer:test` 8건 (총 **31건** Java 단위/E2E)
  - 로컬 Docker 미기동으로 실제 MySQL 8.4.9 `:testbed:integrationTest`는 로컬에서 `NOT_RUN`이며 Linux CI에서 실측 검증한다.

### 로컬 프론트엔드(`ui/`) 검증
- `npm run typecheck` (`tsc --noEmit`): **0 errors**
- `npm test` (`vitest run`): **2 files, 5 tests passed** (`liveRingBuffer.test.ts` 3건, `format.test.ts` 2건)
- `npm run build` (`tsc -b && vite build`): **통과** (`dist/index.html` 0.44 kB, `dist/assets/index-*.css` 10.25 kB, `dist/assets/index-*.js` 388.23 kB)

### 원격 CI
- **GitHub Actions CI (HEAD `da9286f`)**:
  - [CI Run 51721860877](https://github.com/guseoh/Scree/actions/runs/51721860877) — **모두 통과**
  - [Linux (`ubuntu-latest`)](https://github.com/guseoh/Scree/actions/runs/51721860877/job/159890177786): Node 22 UI `npm ci`·`typecheck`·`vitest`·`vite build` + 전체 Gradle 빌드 + Java 단위/E2E 31건 + 실제 MySQL 8.4.9 `:testbed:integrationTest` 8건 통과 (1m 33s)
  - [Windows (`windows-latest`)](https://github.com/guseoh/Scree/actions/runs/51721860877/job/159890178141): Node 22 UI `npm ci`·`typecheck`·`vitest`·`vite build` + 전체 Gradle 빌드 + Java 단위/E2E 31건 통과 (1m 46s)

## 한계 및 후속 과제
- `npm audit` 결과 개발/간접 의존성 경고(1 moderate, 2 critical)가 보고되었으며 런타임 실행은 로컬 루프백 전용이다. 필요 시 Phase 5/6에서 의존성 업그레이드(`vitest`/`vite` 패치)로 정리한다.
- 대상 앱의 `JpaTransactionManager` / Hibernate flush / OSIV 경계 자동 계측과 `scree-spring-boot-starter` 자동 설정 패키징은 **Phase 5**에서 진행한다.
- 병목 시나리오 실험, 자체 오버헤드 벤치마크 및 PawCycle 실전 적용은 **Phase 6**에서 진행한다.
