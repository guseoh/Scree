# ADR 0004 · 내장 SQLite WAL 저장소 및 2단계 WebSocket 실시간 스트리밍 채택

**상태** 채택 (Phase 0 설계 확정, Phase 1~4에서 순차 구현).

## 맥락

[ADR 0003](0003-expanded-mvp-web-ui.md)에서는 로컬 독립 실행형 웹 UI(`scree-server` + `scree-ui`)와 Zero-DB JSONL 인메모리 분석 구조를 채택했다. 그러나 실제 부하 테스트 진단 경험을 재점검한 결과 두 가지 추가 요구가 확인됐다.

1. **캡처 중 실시간 가시성 필요**: 부하 테스트가 30~60초 진행되는 동안 커넥션 풀이 포화되거나 락 경합이 터지는 장면을 종료 후가 아니라 **실시간(Live)**으로 확인하고, 이상 징후가 보이면 즉시 캡처/부하를 제어하고 싶다.
2. **대용량 캡처와 다회 이력 탐색 성능**: 캡처 횟수가 누적되고 단일 캡처당 이벤트가 수십만 건에 이르면, 매번 JSONL을 처음부터 파싱해 메모리에 올리는 방식은 시작 지연, 시간창 줌 조회, 다회 이력 필터링·비교에서 병목이 된다.

동시에 프로파일러의 절대 원칙은 여전히 유지되어야 한다. **대상 Spring 앱(`Target JVM`)은 프로파일러 DB 쓰기나 브라우저 WebSocket 통신을 떠안아서는 안 되며, 측정 대상 MySQL도 절대 오염시켜서는 안 된다.**

## 선택

### 1. `scree-server` 단독 소유 내장 SQLite (WAL 모드)
- `scree-server`가 로컬 단일 파일 DB(`~/.scree/scree.db`)를 단독 소유하고 `WAL(Write-Ahead Logging)` 모드로 운영한다.
- 단일 Writer 스레드의 배치 INSERT와 다중 읽기 전용 커넥션의 웹 UI 조회를 블로킹 없이 병행한다.
- 원시 `events.jsonl`은 **불변 원본 아티팩트(재인덱싱·공유·Perfetto 변환 원본)**로 계속 보존하고, SQLite는 고속 조회·시간창 줌·이력 비교를 위한 영속 인덱스 계층으로 사용한다.
- 추후 PostgreSQL 등 다른 RDBMS로 교체할 수 있도록 `scree-server` 내부에 `CaptureStore` Repository 인터페이스를 둔다.

### 2. 2단계 실시간 스트리밍 파이프라인
- **1단계 (`Target JVM` → 로컬 파일)**: Target JVM의 비동기 Writer 스레드가 `events.jsonl`에 **100~200ms(또는 256건)** 단위로 배치 flush한다. 네트워크 소켓·재연결·백프레셔 로직을 Target JVM에 두지 않고 기존 논블로킹 유한 큐 + 드롭 원칙을 유지한다.
- **2단계 (`scree-server` → SQLite WAL + WebSocket)**:
  - `JsonlTailIngester`가 `events.jsonl`의 바이트 오프셋을 실시간으로 tailing하며 새 줄을 SQLite WAL에 배치 트랜잭션으로 적재한다.
  - 동시에 `LiveTickAggregator`가 **250~500ms 단위 집계·배치(`LIVE_TICK`)**를 만들어 WebSocket(`/ws/captures/{captureId}/live`)으로 `scree-ui`에 브로드캐스트한다.
  - 느린 브라우저 클라이언트로 인해 Ingest가 막히지 않도록 중간 `LIVE_TICK` 병합/드롭 정책을 둔다.

## 검토한 대안

- **저장소 대안 A · Zero-DB 인메모리 JSONL 단독**: 가장 단순하지만 실시간 적재 중 검색·줌과 다회 이력 누적 관리에 불리하고 서버 재시작마다 전체 파일을 다시 파싱해야 한다.
- **저장소 대안 B · Docker 기반 PostgreSQL**: RDBMS 기능과 복합 SQL 분석력은 우수하나, 로컬 진단 도구 실행 시 대상 MySQL 외에 프로파일러용 Postgres 컨테이너를 별도로 띄워야 해 진입 장벽이 높아진다.
- **저장소 대안 C · 대상 MySQL 재사용 (채택 불가)**: 측정 대상 DB에 프로파일러 쓰기 부하와 락을 섞게 되어 실험 자체가 완전히 오염된다.
- **전달 대안 A · Target JVM → `scree-server` 직접 HTTP/WebSocket 배치 푸시**: 원격 컨테이너 환경에는 유리하지만 Target JVM에 네트워크 오류·재연결·송신 버퍼 관리가 추가되어 관측자 효과와 구현 복잡도가 커진다.
- **전달 대안 B · 단건 JDBC 이벤트를 브라우저 WebSocket으로 직접 푸시 (채택 불가)**: 초당 수천~수만 건의 메시지가 브라우저 메인 스레드와 React 상태 트리를 마비시킨다.

## 결과와 재검토 기준

- `scree-capture`는 여전히 DB/WebSocket 의존성 없이 순수 Java + JSONL 배치 flush만 책임진다.
- `scree-server`가 `JsonlTailIngester`, `SqliteCaptureStore(WAL)`, `LiveTickAggregator`, `WebSocket Hub`를 전담한다.
- **재검토 기준**: ① Target 앱이 Docker/원격 머신에 있어 로컬 파일 공유가 어려운 수요가 커지면 `CaptureEventSink` 네트워크 배치 푸시 어댑터를 추가 검토한다. ② 다중 사용자 또는 수십 GB급 장기 이력 보관이 필요해지면 `CaptureStore` 구현체로 PostgreSQL/DuckDB 추가를 검토한다.
