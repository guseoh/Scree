# 개발 로드맵

날짜 대신 구현과 검증 증거를 기준으로 진행한다. 각 Slice의 선행 기술 검증이 실패하면 그 검증에 의존하는 후속 작업을 완료 처리할 수 없다. 작업 시작 시 해당 Slice 계약을 구체화한다.

| Slice | 목표 | 선행 조건 | 완료 기준 |
| --- | --- | --- | --- |
| [0 · Engineering Harness](slices/00-harness.md) | 저장소, 제품 범위, 문서, 빌드/CI, Slice 1 계약 | 저장소 상태와 변경 권한 확인 | 필수 문서 리뷰, 기본 빌드 확인, CI의 실제 상태 기록, 후속 작업 인계 |
| [1 · Connection Lease Capture](slices/01-lease-capture.md) | HTTP·Spring Tx·JDBC 생명주기와 세션 ID를 JSONL로 수집 | Phase 0 문서와 로컬 빌드, 실제 MySQL 8.4 환경 | 실제 DB의 연결·재사용·트랜잭션, 예외·유실·무왕복 세션 ID 검증 |
| 2 · Temporal Attribution Engine | Lease 복원 및 JDBC·비-JDBC 배타적 시간 분해 | 검증된 Slice 1 캡처와 유실 표현 | 완전한 Lease 분해 합계 및 제어 실험 검증, 불완전 경로 처리, Hikari 지표와 측정 경계 비교 |
| 3 · Lock Correlation Engine | 독립 연결의 MySQL 락 관측 및 blocker/waiter 상관관계 | Lease 복원, 물리 세션 매핑, 권한 있는 격리 DB | 제어된 락 경합에서 매핑 검증, 폴링 범위와 미관측·모호 상태 표시 |
| 4 · CLI & Visualization | 로컬 보고서와 Perfetto, k6 분석 흐름 | 시간 분석과 락 상관관계 결과 | 실제 캡처로 CLI·트레이스 생성, 요청·Tx·Lease·SQL과 락 근거 확인 |
| 5 · Engineering Experiments | 외부 I/O, 핫 로우, N+1/Fetch Join, Commit/Rollback, 풀 크기 및 오버헤드 실험 | CLI와 검증된 제어 Testbed | 환경·버전·기준선·오차를 기록한 재현 실험과 참고 도구 비교 |
| 6 · Real-world Integration | PawCycle 상품 조회·Checkout 적용, 사용성 개선, 초기 릴리스 준비 | 실험 근거와 격리 부착 환경 | 도메인 변경 최소화 확인, 수동 진단과 비교, 실제 결과로 설치 문서와 릴리스 판단 |

## 코드 기반 학습

각 Slice는 문제·원리 이해 → 설계·구현 → 실제 코드 기반 학습 → 실험·검증 → 정리 흐름을 따른다. 에이전트는 완료된 구현의 `docs/learning/` 가이드에 문제, 필수 개념, 파일·클래스·메서드, 실행 흐름, 선택과 대안, 공식 소스, 재현 명령, 실제 결과·한계, 이해 점검 질문을 연결한다. 심화 주제는 별도 목록에 둔다. 사용자는 구현과 실험을 바탕으로 이해를 정리하고 학습 상태를 확인한다. 학습은 개발·검증과 병행할 수 있다.
