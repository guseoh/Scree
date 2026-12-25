# Phase 2 검증 결과 · Ingest · SQLite WAL · Analyzer

## 환경 및 범위

- 기준 커밋: `fb53c45` (`main`, Phase 1 구현 및 해설 글 보강 병합 후)
- 작업 브랜치: `feat/phase-2-ingest-sqlite-analyzer`
- 로컬 환경: Windows PowerShell, OpenJDK Temurin 25.0.4.1, Gradle 9.5.1, Spring Boot 4.1.0 BOM (해석된 `sqlite-jdbc`: **`3.53.2.0`**)
- 구현 모듈:
  - `analyzer` (Spring·Connector/J·SQLite 의존성 0): `JsonlEventParser`, `TemporalAttributionEngine`, `CaptureAnalyzer`, `CompareEngine`, `PerfettoExporter`
  - `server`: `CaptureStore` 인터페이스, `SqliteCaptureStore` (WAL 모드, 12테이블 + 9개 복합 인덱스, 단일 Writer + 읽기 전용 Reader 풀), `JsonlTailIngester` (`FileChannel` 바이트 오프셋 tailing + 미완성 줄 버퍼링)

## 검증 결과

### 로컬 빌드 및 테스트
재현 명령:

```powershell
.\gradlew.bat --no-daemon build :testbed:compileIntegrationTestJava
```

- **결과**: `BUILD SUCCESSFUL in 45s` (1회차에 컴파일·테스트 모두 통과)
- `:analyzer:test` — **7건 통과**
  - `JsonlEventParserTest` (2건): 스키마 v2 전 12종 이벤트 + 스키마 v1 하위 호환 기본값 파싱
  - `TemporalAttributionEngineTest` (4건): 배타적 분해 합계 불변식(`sum == leaseEnd - leaseStart`), `COMPLETE → NON_JDBC_RESIDUAL`, `INCOMPLETE → UNKNOWN`, 겹침 구간 `UNKNOWN` 분리 및 `hasOverlappingEvents=true`, 경계 클리핑
  - `CaptureAnalyzerAndCompareTest` (1건): N+1 반복 탐지, OSIV 확장 감지, `peakActiveLeases`, 락 매핑(`MATCHED`/`UNMATCHED`), `CompareEngine` diff, `PerfettoExporter` JSON 출력
- `:server:test` — **4건 통과**
  - `SqliteCaptureStoreTest` (2건): WAL 모드 확인, 12개 테이블·9개 복합 인덱스, 멱등 재적재, **단일 Writer(20배치) vs 4 Reader(160회 조회) WAL 동시성(`SQLITE_BUSY` 0건)**, 시간창 줌/라우트 필터, `deleteCapture` CASCADE, `compare`
  - `JsonlTailIngesterTest` (2건): **한글 멀티바이트 문자 중간 절단 Partial Line 안전성 + 체크포인트 재시작 복구**, 실제 `CaptureSession` + `InstrumentedDataSource` → `events.jsonl` → `JsonlTailIngester` → `SqliteCaptureStore` E2E 검증
- 기존 `:core:test` (5건), `:capture:test` (10건), `:testbed:compileIntegrationTestJava`: 모두 통과

### 관찰 사항 (Java 25 · `sqlite-jdbc`)
- Spring Boot 4.1.0 BOM 환경에서 실제 해석된 `org.xerial:sqlite-jdbc` 버전은 `3.53.2.0`이었다.
- Java 25에서 `SQLiteJDBCLoader`가 네이티브 라이브러리를 로드할 때 `--enable-native-access=ALL-UNNAMED` 경고가 출력됐다. Phase 4 CLI 패키징(`scree serve`) 시 JVM 실행 옵션에 `--enable-native-access=ALL-UNNAMED`를 포함하는 것을 권장한다.
- **GitHub Actions CI (HEAD `befa73f`)**:
  - [CI Run 51690699182](https://github.com/guseoh/Scree/actions/runs/51690699182) — **모두 통과**
  - [Linux (`ubuntu-latest`)](https://github.com/guseoh/Scree/actions/runs/51690699182/job/159788121335): 전체 빌드, 단위/E2E 26건, 실제 MySQL 8.4.9 통합 테스트 통과 (1m 23s)
  - [Windows (`windows-latest`)](https://github.com/guseoh/Scree/actions/runs/51690699182/job/159788121626): 전체 빌드 및 단위/E2E 26건 통과 (1m 17s)

## 한계 및 후속 과제
- 실제 MySQL Performance Schema(`data_locks`, `data_lock_waits`, `threads`) 폴링 수집기는 **Phase 3**에서 구현한다. (분석기/저장소의 락 매핑 경로는 Phase 2에서 미리 준비·단위 검증 완료.)
- WebSocket `LIVE_TICK` 브로드캐스트, REST API 컨트롤러, React/TypeScript/Vite `scree-ui` 대시보드는 **Phase 4** 범위다.
- `scree-spring-boot-starter` 및 `JpaTransactionManager`/OSIV 실제 Hibernate 통합 검증은 **Phase 5** 범위다.
