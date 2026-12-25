# Phase 3 검증 결과 · MySQL 락 폴링 & 상관관계 엔진

## 환경 및 범위

- 기준 커밋: `e7bd132` (`main`, Phase 2 병합 후)
- 작업 브랜치: `feat/phase-3-mysql-lock-correlation`
- 로컬 환경: Windows PowerShell, OpenJDK Temurin 25.0.4.1, Gradle 9.5.1, Spring Boot 4.1.0
- 구현 범위:
  - `capture`: `MySqlLockPoller` (별도 모니터링 연결, 20~500ms 클램핑, Performance Schema `data_lock_waits` + `data_locks` + `threads` 3테이블 조인, 실패 격리 및 재연결), `CaptureSession.recordBackgroundEvent()`, `CaptureController` 연동(`poller.close()` → `session.close()` 순서 보장)
  - `analyzer`: `LockCorrelationEngine` (`POLL_GAP` 감지, `MATCHED`/`AMBIGUOUS`/`UNMATCHED` 매핑, 집계 그래프 뷰 `LockContentionView`)
  - `server`: `CaptureStore.findLocks()`, `SqliteCaptureStore` 스트리밍 중 `LockWaitObservedEvent` 멱등 적재 + `findLocks()` 조회
  - `testbed`: 실제 MySQL 8.4.9 InnoDB 락 경합 통합 테스트 3건 추가 (총 8건)

## 검증 결과

### 로컬 빌드 및 단위 테스트
재현 명령:

```powershell
.\gradlew.bat --no-daemon build :testbed:compileIntegrationTestJava
```

- **로컬 빌드 결과**: `BUILD SUCCESSFUL` (`.\gradlew.bat --no-daemon build :testbed:compileIntegrationTestJava`, 총 **28건 통과**)
- `:capture:test` — **11건 통과** (`MySqlLockPollerTest` 1건 — 0행 / 권한 오류 1142 격리 / 재연결 후 2행 복구 + 기존 10건)
- `:analyzer:test` — **8건 통과** (`LockCorrelationEngineTest` 1건 — `MATCHED`/`AMBIGUOUS`/`UNMATCHED`, `POLL_GAP`, 그래프 집계 + 기존 7건)
- `:server:test` — **4건 통과** (`SqliteCaptureStoreTest` `findLocks()` 노드/엣지/`EXTERNAL_SESSION` + `findLeaseDetail` 락 엣지 검증 포함)
- `:core:test` — **5건 통과**
- `:testbed:compileIntegrationTestJava` — **통과** (MySQL 8.4.9 락 경합 통합 테스트 3건 컴파일 확인)
- **GitHub Actions CI (HEAD `33bc77c`)**:
  - [CI Run 51693464335](https://github.com/guseoh/Scree/actions/runs/51693464335) — **모두 통과**
  - [Linux (`ubuntu-latest`)](https://github.com/guseoh/Scree/actions/runs/51693464335/job/159797300963): 전체 빌드, 단위 28건, 실제 MySQL 8.4.9 통합 테스트 **8건** 통과 (InnoDB 락 경합 `MATCHED`/`MATCHED`, 외부 세션 `UNMATCHED`, 폴러 권한 오류 격리 포함, 1m 32s)
  - [Windows (`windows-latest`)](https://github.com/guseoh/Scree/actions/runs/51693464335/job/159797300615): 전체 빌드 및 단위 28건 통과 (1m 13s)
- 로컬 Docker 미기동으로 실제 MySQL 8.4.9 통합 테스트는 로컬에서 `NOT_RUN`이며 위 Linux CI에서 실측 검증했다.

## 한계 및 후속 과제
- 폴링 방식 특성상 폴링 간격(`20~500ms`, 기본 `50ms`)보다 훨씬 짧은 순간 락 대기는 관측되지 않을 수 있으며, `POLL_GAP`으로 공백 구간을 그대로 노출한다.
- 락 관측 시간은 독립 근거로 보존하고 `JDBC_EXECUTE` 경과 시간에서 차감하지 않는다.
- WebSocket `LIVE_TICK` 브로드캐스트, REST API 및 React/TypeScript/Vite `scree-ui` 6개 화면은 **Phase 4**에서 구현한다.
