# ADR 0003 · 로컬 독립 실행형 웹 UI 및 확대 MVP 범위 채택

**상태** 채택 (구현 전 상세 설계 완료 단계).

## 맥락

초기 Scree 설계([SPEC](../development/SPEC.md) 초안)는 CLI 요약 리포트와 Perfetto Trace Event Format 내보내기를 최종 출력으로 두고, 웹 대시보드와 SQL 문자열 수집을 초기 범위에서 제외했다.

실제 부하 테스트 진단 워크플로우와 도구 사용성을 재검토한 결과 다음 한계가 확인됐다.

1. **도메인 특화 뷰의 부재**: Perfetto는 범용 트레이스 뷰어이므로 커넥션 풀 슬롯별 점유 현황, 원인별 시간 비중(SQL vs 커밋/롤백 vs 비-JDBC vs 락), MySQL Blocker ↔ Waiter 그래프, 튜닝 전후(Before-After) 정량 비교를 한 화면에서 직관적으로 제공하기 어렵다.
2. **SQL 식별자 부재로 인한 진단 단절**: `jdbcMethod`(`executeQuery`)만으로는 N+1 반복 쿼리나 핫 로우를 유발한 특정 쿼리 패턴을 구분할 수 없다.
3. **캡처 윈도우 제어의 불편함**: 앱 시작~종료 전체를 기록하는 방식은 부하 테스트 워밍업 노이즈를 포함하고 파일 크기를 불필요하게 키운다.
4. **JPA/Hibernate + OSIV 간극**: 실제 Spring Boot 서비스의 주요 커넥션 점유 원인(OSIV, Hibernate flush, 지연 로딩)은 `JdbcTransactionManager` 기반 Testbed만으로 검증하기 어렵다.

## 선택

1. **로컬 독립 실행형 웹 UI (`scree-server` + `scree-ui`) 채택**
   - 별도 시계열 DB나 상시 APM 서버를 도입하지 않고, 기존 JSONL 파일 계약을 그대로 유지하는 로컬 HTTP 서버(`scree serve`)와 **React + TypeScript + Vite** SPA를 제공한다.
   - Perfetto 내보내기는 주 출력에서 보조 내보내기 기능으로 전환해 호환성을 유지한다.
2. **확대 MVP 6대 기능 확정**
   - ① 전용 커넥션 풀 타임라인 뷰, ② MySQL 락 경합 분석 뷰, ③ 정규화 SQL(Fingerprint) 집계 및 N+1·느린 쿼리 핫스팟, ④ 웹 UI 기반 실시간 캡처 Start/Stop 제어, ⑤ JPA/Hibernate + OSIV 지원 및 `scree-spring-boot-starter` 자동 설정, ⑥ 부하 테스트 Before-After 비교.
3. **정규화 SQL 보안 경계 정의**
   - SQL 원문과 바인딩 값은 계속 제외하되, 리터럴과 `IN (...)` 목록을 `?`로 치환한 정규화 템플릿과 해시(`sqlFingerprint`)를 수집한다. 민감 식별자 유출 우려가 있는 경우 해시 전용 모드를 선택할 수 있다.
4. **로컬 제어 엔드포인트 안전 가드**
   - 대상 앱의 캡처 Start/Stop 제어 엔드포인트는 기본 비활성화되며, 활성화 시에도 루프백(`127.0.0.1` / `::1`) 요청만 허용한다.

## 검토한 대안

- **대안 A · 기존 CLI + Perfetto 단독 유지**: 구현량은 적으나 커넥션 풀 특화 비교·락 그래프·N+1 집계 UX가 부족하고 실시간 캡처 제어가 불편하다.
- **대안 B · 대상 Spring 앱 내장형 웹 UI (`/scree`)**: 배포는 단순하나 대상 앱의 의존성·메모리·정적 리소스·분석 CPU 부담이 부하 테스트 대상 JVM에 직접 섞여 관측자 효과가 커진다.
- **대안 C · 상시 수집 서버 + 별도 저장 DB(PostgreSQL/ClickHouse)**: 다중 이력 관리에는 유리하나 로컬 진단 도구로서 설치·운영 복잡도가 과도하게 커져 핵심 프로파일링 완성도를 저해한다.

## 결과와 재검토 기준

- `scree-core`, `scree-analyzer`, `scree-server`, `scree-ui`, `scree-spring-boot-starter`로 모듈 경계를 명확히 분리하고, 구현 전 [시스템 설계](../design/system-design.md), [ERD 및 데이터 모델](../design/erd-and-data-model.md), [API 계약](../design/api-contract.md), [웹 UI/UX 설계](../design/ui-ux-design.md)를 정본으로 확정한다.
- 대용량 캡처(예: 단일 파일 수백 MB 이상)에서 인메모리 분석 한계가 확인되면 `scree-server` 내부 캐시 계층에 한해 내장 SQLite/DuckDB 도입을 별도 ADR로 재검토한다.

> **업데이트 (ADR 0004)**: 실시간 스트리밍(WebSocket Live Tick)과 대용량·다회 이력 탐색 요구가 확정됨에 따라, 저장소와 스트리밍 계층은 [ADR 0004](0004-realtime-streaming-and-sqlite-wal.md)에 의해 **`scree-server` 단독 소유 내장 SQLite (WAL 모드) + 2단계 실시간 스트리밍 파이프라인**으로 확장되었다.
