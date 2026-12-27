# Scree 제품 계약

## 목적

Scree는 Java/Spring 애플리케이션을 부하 테스트할 때 커넥션 획득 대기, 대여 이후 점유, 트랜잭션과 JDBC/JPA 작업, 정규화 SQL 패턴, MySQL 락 관계를 연결해 진단하는 **로컬 독립 실행형 실시간 웹 프로파일러**다. 별도 외부 APM 서버나 분산 시계열 DB 없이 로컬에서 실행해, 캡처 진행 중 **WebSocket 라이브 스트리밍**으로 병목을 즉시 관찰하고 종료 후 **내장 SQLite(WAL 모드)**에 적재된 전체 데이터를 심층 탐색·비교한다. 가능하면 Spring Boot Starter 의존성과 최소 설정만으로 적용한다.

사용 흐름은 다음과 같다.

```text
Spring 앱에 Starter 부착 → 로컬 웹 UI(scree serve) 실행 → 부하 테스트 중 웹 UI에서 캡처 Start/Stop
  → Target JVM이 events.jsonl에 배치 flush (JDBC/JPA + MySQL 락)
  → scree-server가 실시간 Tail → 내장 SQLite(WAL) 배치 적재 + WebSocket Live Tick(250~500ms) 푸시
  → 실시간 모니터링 및 종료 후 전체 타임라인·락·SQL·Before-After 비교
```

전체 단계와 완료 기준은 [로드맵](ROADMAP.md)에 정의한다.

## 요구사항의 근거

| 공개 기록 | 관측 또는 질문 | 도출한 요구사항 |
| --- | --- | --- |
| [PawCycle #314](https://github.com/guseoh/pawcycle-commerce/issues/314) | 격리 Catalog 실험에서 풀 최대치, 대기 증가와 긴 점유가 함께 관측됐다. 점유 시간의 세부 귀속은 당시 추가 계측 과제였다. | 풀 슬롯 타임라인에서 개별 획득·점유 구간과 원인별 시간 비중을 같은 시간축으로 확인한다. |
| [PawCycle #333](https://github.com/guseoh/pawcycle-commerce/issues/333) | 로컬 Checkout 실험에서 대기·점유·커밋 지표와 자원 사용량을 따로 확인했다. 여러 원인 후보를 구분하는 실험을 설계했다. | 요청·트랜잭션·정규화 SQL(N+1/느린 쿼리)·비-JDBC 잔여 시간을 연결하고, 근거가 불확실하면 그대로 표시한다. |
| [PawCycle PR #104](https://github.com/guseoh/pawcycle-commerce/pull/104) | 격리 MySQL에서 일부 락 관계가 폴링에 나타났고, 일부 차단은 상대 세션을 폴링에서 직접 포착하지 못했다. | 폴링 관측 구간, 미관측 공백(blind spot) 및 세션 매핑 근거를 보존해 락 경합 뷰로 보여준다. |

## 범위 (확대 MVP 포함)

### 포함 범위
- **대상 런타임**: 동기 Servlet Spring Boot, 일반 JDBC 및 Spring 트랜잭션(`JdbcTransactionManager`, `JpaTransactionManager` + Hibernate/OSIV), HikariCP(단일 및 Primary/Replica 멀티 DataSource), MySQL 8.4 및 PostgreSQL, `RestTemplate`/`RestClient` 외부 HTTP 호출.
- **사용 환경**: 로컬 또는 격리된 부하 테스트 환경. 대상 애플리케이션의 트랜잭션 정책과 OSIV 설정을 변경하지 않고 보존한다.
- **실시간 스트리밍 & 로컬 저장소 (`scree-server`)**:
  - **2단계 실시간 스트리밍**: `events.jsonl` 실시간 Tail → `scree-server` 집계·배칭(250~500ms) → WebSocket `LIVE_TICK` 푸시.
  - **내장 SQLite (WAL 모드)**: `scree-server`가 단독 소유하는 `~/.scree/scree.db`로 대용량 캡처(100k+ 이벤트 검증)·다회 이력·시간창 줌 조회를 고속 처리(대상 JVM은 직접 DB에 쓰지 않으며, 저장 계층은 `CaptureStore` 인터페이스로 추상화).
- **로컬 독립 실행형 웹 UI (`scree-server` + `scree-ui`) 및 독립 CLI**:
  - **캡처 제어 (Start/Stop + Live Mode + 1클릭 데모 + JSONL 임포트)**: 대상 앱 재시작 없이 로컬 제어 엔드포인트로 단기 캡처, 데모 시나리오 즉시 적재, `events.jsonl` 드래그&드롭 임포트 지원.
  - **Overview 대시보드**: 풀 포화도, P50/P95/P99 획득 대기·점유 시간, 100% 배타적 원인 분해(`EXTERNAL_IO_OBSERVED` 포함), 데이터 완전성 상태, Markdown(`.md`) 리포트 내보내기.
  - **전용 커넥션 풀 타임라인**: Canvas 2D 물리 세션별 Lease 시각화, 42px 미니맵 스크러버, `#lease/라우트` 강조 검색, 멀티 풀 필터, 키보드 단축키(`W/S/A/D/0/Esc`), 50ms 이상 슬로우 Lease `CALL SITE` 인스펙터.
  - **락 경합 분석 뷰**: MySQL/PostgreSQL Blocker ↔ Waiter 토폴로지 그래프, **Root Blocker** 강조, **데드락 순환** 탐지, `POLL_GAP` 공백 표시.
  - **정규화 SQL(Fingerprint) 집계 및 N+1·느린 쿼리 핫스팟**: 리터럴 마스킹 SQL 템플릿/해시 집계와 요청·Lease 단위 반복 호출 탐지.
  - **Before-After 비교 & 오프라인 CLI CI 게이트**: 두 캡처의 정량 Δ 대조 + Markdown/Perfetto 내보내기, 독립 CLI(`scree analyze` / `compare` / `check`)를 통한 CI 회귀 차단.
- **Spring Boot Starter 자동 설정**: 단일/멀티 `DataSource` 자동 래핑, 필터·트랜잭션 리스너·외부 HTTP 인터셉터·MySQL/PostgreSQL 락 폴러·로컬 제어 엔드포인트 자동 등록.

### 제외 범위 (Non-Goals)
- 범용 APM, 상시 운영(Production) 모니터링, SaaS·클라우드 관측, 분산 추적(Multi-service tracing).
- 별도 외부/분산 시계열 DB(ClickHouse, Prometheus, 외부 DB 클러스터 등) 운영, 복잡한 메시지 브로커 스트리밍 파이프라인, AI 자동 진단.
- WebFlux·범용 비동기 컨텍스트 전파, XA·분산 트랜잭션.

## 기술 학습과 참고 구현

직접 계측 경계와 분석 엔진을 설계하고 실제 환경에서 비용과 정확성을 비교한다. 직렬화, 내장 DB, 웹 서버, 프론트엔드 UI 프레임워크, 테스트 컨테이너처럼 부수적이거나 표준화된 계층에는 검증된 라이브러리를 활용한다. BootUI, JDBCLens, FlexyPool, datasource-proxy, P6Spy, WhaTap, Datadog, Percona PMM은 설계와 측정 방법의 참고 자료로 사용한다.

## 데이터와 증거

- **로컬 이중 보관 역할 분담**: 원시 불변 아티팩트는 전용 로컬 디렉터리의 `events.jsonl`에 저장하고, 고속 조회·시간창 줌·다회 비교를 위한 인덱싱 저장소는 `scree-server`가 단독 소유하는 `~/.scree/scree.db` (SQLite WAL 모드)에 둔다. 대상 MySQL은 프로파일러 저장소로 절대 사용하지 않는다.
- **민감 데이터 기본 제외**: 원시 SQL 본문, 바인딩 파라미터 값, 문자열·숫자 리터럴, 요청 본문·쿼리 문자열, 인증 정보 및 원시 예외 메시지는 기본 수집에서 제외한다.
- **정규화 SQL(Fingerprint) 경계**: SQL 핫스팟과 N+1 진단을 위해 리터럴과 `IN (...)` 목록을 `?`로 치환한 **정규화 SQL 템플릿과 해시**만 기록한다. 동적 SQL에 민감 식별자가 포함될 위험이 있는 환경에서는 템플릿 저장을 끄고 해시만 기록하는 모드를 제공한다.
- **재현과 공유**: 재현 가능한 코드는 `experiments/`에 두고 선별·비식별화한 결과는 `results/`에서 관리한다. 결과에는 커밋·런타임·의존성 버전, 재현 명령, 실측 범위와 관측 한계를 기록하며 가설과 실측을 구분한다.

계측 및 분석 공통 계약은 [아키텍처](../architecture.md), 주요 아키텍처 결정은 [ADR 0002](../decisions/0002-lease-observation.md) · [ADR 0003](../decisions/0003-expanded-mvp-web-ui.md) · [ADR 0004](../decisions/0004-realtime-streaming-and-sqlite-wal.md), 상세 설계는 [시스템 설계](../design/system-design.md), [ERD 및 데이터 모델](../design/erd-and-data-model.md), [API 계약](../design/api-contract.md), [웹 UI/UX 설계](../design/ui-ux-design.md), Phase 0 해설 글은 [phase-00-architecture-and-design.md](../guides/phase-00-architecture-and-design.md)에 정의한다.
