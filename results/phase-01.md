# Phase 1 검증 결과 · Capture 코어 & 실시간 제어

## 환경 및 범위

- 기준 커밋: `1a20eca` (`main`, Phase 0 설계 확정 + PR #2 Slice 1 기반 병합 후)
- 작업 브랜치: `feat/phase-1-capture-core-and-control`
- 로컬 환경: Windows PowerShell, OpenJDK Temurin 25.0.4.1, Gradle 9.5.1, Spring Boot 4.1.0
- 로컬 Docker 데몬이 실행 중이 아니므로 `:testbed:integrationTest` (실제 MySQL 8.4.9)는 **로컬에서 미실행(`NOT_RUN`)**하고, PR의 GitHub Actions Linux CI에서 실측 검증한다.

## Slice 1 초안 대비 주요 개선 내역

| 영역 | Slice 1 초안 (`4fb099f`) | Phase 1 고도화 | 개선 이유 |
| --- | --- | --- | --- |
| 모듈 및 이벤트 모델 | `capture` 단독, `Map<String, Object>` 스키마 v1 | 순수 Java `core` 모듈 + `ScreeEvent` sealed `record` 12종 (스키마 v2) | 프레임워크 무의존 공유 계약 확보, 힙 할당 절감, Analyzer와의 컴파일 타임 정합성 보장 |
| Hot Path 동시성 | 단일 `synchronized (gate)` 2회 획득 | 64비트 `AtomicLong state` (accepting 비트 + active 카운트) CAS + `publishing` 2단계 확인 + `AtomicLong` 카운터 | 고동시성 부하 테스트에서 프로파일러 자체 락 경합(Observer Effect) 제거 |
| 파일 flush | 이벤트 1건마다 `writeLine`, 종료 시 flush | 100~200ms (`150ms`) 또는 256건 배치 `drainTo` + 주기적 `flush()` | 디스크 쓰기 호출 수 절감 및 향후 `JsonlTailIngester` 실시간 Tail 가시성 확보 |
| SQL 식별 | SQL 문자열 완전 제외 (`jdbcMethod`만 기록) | `SqlNormalizer` (`NORMALIZED` / `HASH_ONLY` / `OFF`) — 리터럴/`IN (...)`/주석 마스킹 + SHA-256 16자 해시 | 민감 파라미터는 차단하면서 N+1·느린 쿼리·핫 로우 원인 패턴 식별 가능 |
| 캡처 생명주기 | 앱 시작~종료 단일 `CaptureSession` 고정 | `CaptureController` (`IDLE ↔ CAPTURING ↔ DRAINING`) + `meta.json` 원자적 기록 + 자동 종료 타이머 | 앱 재시작 없이 부하 테스트 피크 구간만 다회 단기 캡처 가능 |
| 제어 API | 없음 | `CaptureControlFilter` (`/internal/scree/{status,captures/start,captures/stop}`) + 루프백·`prod` 프로필 차단 가드 | 로컬 웹 UI(`scree-server`)에서 안전한 원격 Start/Stop 제어 기반 마련 |

## 검증 결과

### 로컬 빌드 및 단위 테스트
재현 명령:

```powershell
.\gradlew.bat --no-daemon build :testbed:compileIntegrationTestJava
```

- `:core:test` — **5건 통과** (`SqlNormalizerTest`: 리터럴 마스킹, 식별자 숫자 보존, 이스케이프 따옴표/주석, `IN (...)` 축약, `HASH_ONLY`/`OFF`, 구문 분류, 512자 절단)
- `:capture:test` — **10건 통과** (`CaptureFailureTest` 5건, `CaptureSessionConcurrencyTest` 1건 — 16스레드 × 200건 동시 스트레스 카운터 정합성, `CaptureControllerTest` 2건 — 다회 Start/Stop, `meta.json`, 자동 종료 타이머, `CaptureControlFilterTest` 2건 — HTTP 상태 코드, 루프백/prod 가드, 비활성 pass-through)
- `:testbed:compileIntegrationTestJava` — **통과** (MySQL 8.4.9 통합 테스트 컴파일 확인)
- **로컬 빌드 결과**: `BUILD SUCCESSFUL in 1m 21s` (`15 actionable tasks`)
- **발견 및 수정한 문제**:
  1. `CaptureControlFilter.java`의 multi-catch(`IllegalArgumentException | RuntimeException`)를 `RuntimeException`으로 정리.
  2. `capture/build.gradle`에 `testImplementation 'jakarta.servlet:jakarta.servlet-api'` 추가(`CaptureControlFilterTest` 테스트 디스커버리 오류 해결).
  3. `CaptureRequestFilter.shouldNotFilter()`에서 제어 경로 접두사(기본 `/internal/scree`, 커스텀 `scree.control.base-path` 연동)를 제외해 `/captures/stop` 자기 관측(`inFlight == 1` → `INCOMPLETE`) 레이스 예방.
  4. `CaptureControllerTest.autoStopsWhenDurationElapses()`에서 `active.set(null)` 직후 `DRAINING` 구간 동안 `lastCompleted`를 조기 확인하던 대기 조건을 `IDLE` 상태 복귀까지 대기하도록 수정.
- **GitHub Actions CI (HEAD `6a22374`)**:
  - [CI Run 51687788128](https://github.com/guseoh/Scree/actions/runs/51687788128) — **모두 통과**
  - [Linux (`ubuntu-latest`)](https://github.com/guseoh/Scree/actions/runs/51687788128/job/159778513234): 빌드, `:core:test`, `:capture:test`, 및 실제 MySQL 8.4.9 `:testbed:integrationTest` 5건 통과 (1m 23s)
  - [Windows (`windows-latest`)](https://github.com/guseoh/Scree/actions/runs/51687788128/job/159778513683): 빌드 및 단위 테스트 통과 (1m 11s)

### 한계 및 후속 과제
- 실시간 Tail Ingest, 내장 SQLite WAL 저장, 배타적 시간 분해, SQL/N+1 집계 및 Before-After 비교 엔진은 **Phase 2** 범위다.
- 별도 모니터링 연결의 MySQL Performance Schema 락 폴링 및 상관관계 매핑은 **Phase 3** 범위다.
- WebSocket `LIVE_TICK` 브로드캐스트와 `scree-ui` 웹 대시보드는 **Phase 4** 범위다.
- `scree-spring-boot-starter` 및 `JpaTransactionManager`/OSIV 검증은 **Phase 5** 범위다.
