# 개발 로드맵

날짜 대신 구현과 검증 증거를 기준으로 진행한다. 각 Phase는 **설계 확정 → 구현·실측 → 완결된 설명 글 정리(`docs/guides/phase-NN-*.md`)** 흐름을 따른다. 선행 기술 검증이 실패하면 그 검증에 의존하는 후속 단계를 완료 처리하지 않는다.

## Phase 0 ~ Phase 6 단계표

| Phase | 목표 및 주요 산출물 | 기존 Slice 매핑 | 완료 기준 | 해설 글 (`docs/guides/`) |
| --- | --- | --- | --- | --- |
| **Phase 0 · 전체 설계 확정** | 실시간 스트리밍(WebSocket) + 내장 SQLite WAL 반영 아키텍처·ERD/물리 DDL·API/WS 계약·UI 설계 최종 확정 | [Slice 0](slices/00-harness.md) 확장 | 정본 문서·ADR 0003/0004·상세 설계 4편·링크 정합성 검토 완료 | [phase-00-architecture-and-design.md](../guides/phase-00-architecture-and-design.md) |
| **Phase 1 · Capture 코어 & 실시간 제어** | `scree-core`(스키마 v2, SQL 정규화) + `scree-capture`(Lock-Free Hot Path, 동적 `CaptureController`, Start/Stop 제어 API, 주기적 배치 flush) + 실제 MySQL 8.4 통합 검증 | [Slice 1](slices/01-lease-capture.md) 기반 + 보완 | 전역 락 제거, SQL 마스킹 검증, 앱 재시작 없는 Start/Stop 다회 캡처 및 무왕복 세션 ID 실측 검증 | `phase-01-jdbc-capture-and-lockfree.md` |
| **Phase 2 · Ingest · SQLite WAL · Analyzer** | `scree-server`의 `JsonlTailIngester`(바이트 오프셋 tail·배치 INSERT) + SQLite WAL 스키마/인덱스 + `scree-analyzer`(배타적 시간 분해, SQL/N+1 집계, Before-After 비교) | 신규 (Analyzer + Storage) | 재시작 멱등 적재, WAL 동시 읽기/쓰기 검증, 완전한 Lease 시간 분해 합계 불변식, N+1·Before-After diff 검증 | `phase-02-storage-and-attribution.md` |
| **Phase 3 · MySQL 락 폴링 & 상관관계** | 별도 모니터링 연결 Performance Schema(`data_locks`, `data_lock_waits`, `threads`) 폴러 + Blocker/Waiter ↔ Lease 매핑 | 신규 (Lock Engine) | 제어된 실제 MySQL 8.4 락 경합 매핑 검증, `LOCK_POLL_SAMPLE` 공백 구간 및 모호/미관측 보존 확인 | `phase-03-mysql-lock-correlation.md` |
| **Phase 4 · WebSocket & 웹 UI (확대 MVP 완성)** | `scree-server` REST + WebSocket Live Tick(250~500ms) + `scree-ui`(React/TS/Vite) 6개 화면(Live Capture Control, Overview, Canvas 2D Pool Timeline, Lock Graph, SQL Hotspots, Before-After Compare) + Perfetto 보조 export | 신규 (Realtime + Web UI) | 실제 MySQL 부하 중 Start → 라이브 스트리밍 → Stop → 전체 탐색·Compare E2E 검증 | `phase-04-realtime-streaming-and-ui.md` |
| **Phase 5 · Spring Boot Starter & JPA/OSIV** | `scree-spring-boot-starter`(`DataSource` 자동 래핑 `BeanPostProcessor`, `JpaTransactionManager`/Hibernate flush + OSIV 검증) | 신규 (Starter + JPA) | 도메인 코드 무변경 자동 부착, OSIV on/off 및 지연 로딩 구간이 타임라인·잔여 시간에 정확히 표시됨을 검증 | `phase-05-spring-starter-and-osiv.md` |
| **Phase 6 · 공학 실험 · 벤치마크 · 실전 적용** | 외부 I/O, 핫 로우 락, N+1 vs Fetch Join(Before-After), OSIV, 풀 크기 및 Scree 자체 오버헤드 실험 + PawCycle 적용 | 신규 (Experiments + Integration) | 환경·버전·기준선·오차를 기록한 재현 실험, 참고 도구 비교, PawCycle 실제 부착 Before-After 리포트 완성 | `phase-06-experiments-and-benchmark.md` |
| **Post-MVP 고도화 (Track A~D · 완료)** | **A**: 외부 HTTP I/O(`EXTERNAL_IO_OBSERVED`)·Call-Site(`StackWalker`)·Root Blocker/데드락 · **B**: CLI `analyze`/`compare`/`check` CI 게이트·Markdown·JSONL 임포트 · **C**: PostgreSQL(`pg_locks`)·멀티 DataSource · **D**: 타임라인 미니맵·단축키·100k 스케일·JMH 1.37 | 확장 트랙 (PR #19~#24) | 전 트랙 단위·통합·스케일·JMH 및 Linux/Windows CI 통과 후 `main` 반영 완료 | [README.md](../../README.md) |

## 단계별 설명 글과 기술 블로그 연계

각 Phase가 끝나면 요약 노트가 아니라 **나중에 혼자 읽어도 원리·트레이드오프·구현 맥락을 온전히 이해할 수 있는 설명 글**을 `docs/guides/phase-NN-*.md`에 작성한다. 모든 글은 다음 6부 구성을 따른다.

1. 이 단계에서 해결하려는 문제 (왜 필요한가?)
2. 꼭 알아야 할 핵심 개념 (원리부터 차근차근 설명)
3. 설계 선택과 트레이드오프 (대안 비교와 선택 이유)
4. 실제 구현 구조와 실행 흐름 (핵심 파일·클래스·데이터 흐름 연결)
5. 검증 결과 및 시행착오·개선 기록 (실측 수치, 겪은 문제와 해결)
6. 기술 블로그 추천 주제 & 글 구성 초안 (제목 2~3개 + 섹션 아웃라인)

큰 구조·계약 결정은 `docs/decisions/`(ADR)에 별도로 짧게 유지하고, 실측 증거는 `results/`에 보존한다.
