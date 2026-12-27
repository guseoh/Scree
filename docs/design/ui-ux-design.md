# Scree 웹 UI/UX 설계

이 문서는 `scree-ui`(React 19 + TypeScript + Vite)의 디자인 시스템, **True Black 모노크롬 다크 모드 + 라이트 모드**, **한국어 기본 + `한/EN` 전환**, **Live Mode 실시간 스트리밍 UX**, 6개 핵심 화면의 레이아웃과 인터랙션을 정의한다.

---

## 1. 디자인 원칙과 시각 언어

1. **진단 속도 최우선(Evidence-First)**: 장식과 중복 정보를 제거하고 핵심 KPI·시간축·근거 배지를 전면에 배치한다. 어느 화면에서든 Lease ID, Lock 노드, SQL 샘플 Lease를 클릭하면 컨텍스트를 잃지 않고 우측 **3-탭 Inspector Drawer**로 드릴다운한다.
2. **True Black 모노크롬 + 데이터 전용 시맨틱 컬러**: 크롬(배경·카드·테두리·CTA)은 순수 무채색(True Black `#09090b` / `#111113`, 라이트 `#fafafa` / `#ffffff`)으로 절제하고, 유채색은 **배타적 원인 카테고리 및 이상 징후/경고 배지**에만 사용한다.
3. **불확실성의 정직한 시각화**: `INCOMPLETE` 캡처, `AMBIGUOUS` 락 매핑, `POLL_GAP`(폴링 공백), `UNKNOWN` 시간 구간은 숨기지 않고 해치 패턴·경고 배지로 명확히 구분한다.

### 색상 토큰 (`ui/src/styles/design-tokens.css`)

| 용도 / 카테고리 | 토큰 이름 | Dark (True Black) | Light | 의미 |
| --- | --- | --- | --- | --- |
| 배경 / 표면 | `--bg-canvas` / `--bg-surface` | `#09090b` / `#111113` | `#fafafa` / `#ffffff` | 고대비 무채색 작업 공간 |
| 경계 / 보조 텍스트 | `--border-subtle` / `--text-muted` | `#222226` / `#71717a` | `#e4e4e7` / `#71717a` | 그리드·타임라인 눈금 |
| Primary CTA | `--accent-primary` | `#f4f4f5` | `#18181b` | 모노크롬 주요 버튼 |
| `JDBC_EXECUTE` | `--cat-jdbc-exec` | `#34d399` | `#10b981` | 실제 SQL 실행 구간 |
| `EXTERNAL_IO_OBSERVED` | `--cat-ext-io` | `#60a5fa` | `#2563eb` | 트랜잭션 내 관측된 외부 HTTP I/O |
| `JDBC_COMMIT_ROLLBACK` | `--cat-jdbc-tx` | `#a78bfa` | `#7c3aed` | 커밋·롤백 및 OSIV 경계 점선 |
| `JDBC_OTHER` | `--cat-jdbc-other` | `#71717a` | `#71717a` | `prepareStatement`, `setAutoCommit`, `close` |
| `NON_JDBC_RESIDUAL` | `--cat-residual` | `#fb923c` | `#ea580c` | 커넥션 점유 중 미관측 비-JDBC 잔여 시간 |
| `ACQUIRE_WAIT` | `--cat-wait` | `#facc15` | `#ca8a04` | 커넥션 풀 획득 대기 리드선 |
| `LOCK_CONTENTION` / Error | `--cat-lock` / `--cat-error` | `#f87171` | `#dc2626` | 락 대기 · Root Blocker · 획득 실패 |
| `UNKNOWN` / `POLL_GAP` | `--cat-unknown` | `#52525b` + 사선 해치 | `#71717a` + 사선 해치 | 유실·겹침·미관측 공백 |

### 타이포그래피 & 다국어
- UI 본문: `Pretendard Variable` / `Pretendard` / `Inter`
- 숫자·시간·SQL·ID: `JetBrains Mono` (`font-variant-numeric: tabular-nums` 적용)
- 기본 로케일: 한국어(`ko`), 상단 `한/EN` 토글로 즉시 영어(`en`) 전환 (`localStorage` 영속화)

---

## 2. 정보 구조(IA) 및 글로벌 레이아웃

- **상단 글로벌 바 (`GlobalTopBar`)**: 캡처 선택 드롭다운, 대상 앱 연결 상태(`앱 연결됨`/`앱 미연결`), 빠른 캡처 Start/Stop, `Perfetto` 다운로드, `한/EN` 토글, 다크/라이트 테마 토글.
- **좌측 사이드바 (`SidebarNav`)**: 6개 핵심 뷰 (`캡처`, `개요`, `타임라인`, `락 경합`, `SQL`, `비교`).
- **우측 3-탭 Inspector Drawer (`InspectorDrawer`, 리사이즈 가능, `Esc`로 닫기)**:
  - 상단 요약: 상태 배지(`CLOSED`/`LOCK WAIT`/`OSIV`/`커밋 후 유휴`), 획득 대기/점유 시간, 트랜잭션 요약, **50ms 이상 슬로우 Lease `CALL SITE`** 박스, 배타적 시간 분해 미니 바.
  - 3개 탭: `SQL · 호출`(JDBC + `EXTERNAL_IO` 시간순 목록), `시간 구간`(배타적 슬라이스), `락 근거`(Blocker/Waiter 링크).

---

## 3. 6개 핵심 화면 구성

### 3.1 캡처 제어 및 이력 (`/captures`)
- 대상 앱 연결 상태 바 + 접이식 `연결 설정` / `새 캡처` 패널 (평상시 시각적 잡음 최소화).
- **1클릭 샘플 불러오기 (`POST /api/demo/seed`)**: 대상 Spring Boot 앱 없이도 체크아웃 Before/After 샘플 2건을 즉시 적재해 모든 화면 체험.
- **JSONL 가져오기 (`POST /api/captures/import`)**: 상단 버튼 또는 화면 드래그&드롭으로 외부 `events.jsonl` 파일을 즉시 임포트.
- 하단 이력 테이블: 라벨/태그 검색·인라인 수정, Reindex, 삭제, 2건 선택 시 즉시 `/compare` 이동.

### 3.2 개요 대시보드 (`/captures/:id/overview`)
- 이상 징후 칩 스트립(`외부 HTTP I/O`, `락 대기`, `N+1 의심`, `OSIV 연장`, `커밋 후 유휴 점유`, `동시 점유`, `트랜잭션 안 외부 호출`, `반복 획득`, `비-JDBC 잔여`) — 클릭 시 해당 진단 화면으로 즉시 이동.
- 4종 KPI 카드(최대 동시 점유/풀 크기, P95 획득 대기, P95 점유 시간, 감지된 병목 요약) + **Markdown (`.md`) 리포트 다운로드** 버튼.
- **커넥션 사용 경고 표**: 유형, 라우트, 요청 수, 내용(최대 동시 점유와 풀 크기 / 호출 대상·횟수·합계 / 최대 획득 횟수), 사례 Lease 링크. 경고가 없으면 표시하지 않는다.
- 완전성 주의 배너는 경고 코드를 문장으로 풀어 쓰고, 측정 오류로 잃은 건수와 앱에 영향이 없음을 알린다.
- 100% 배타적 Lease 시간 분해 스택 바 + 주요 병목 라우트 테이블(`요청당 SQL`과 `Lease당 SQL`을 함께 표시).

### 3.3 풀 타임라인 (`/captures/:id/timeline`)
- **42px Canvas 2D 미니맵 스크러버 (`TimelineMinimap`)**: 전체 캡처 개요를 한눈에 표시하며 클릭 점프·드래그 스크럽으로 뷰포트 이동.
- **60fps Canvas 2D 메인 타임라인 (`TimelineCanvas`)**:
  - 휠 줌, 드래그 팬, `Shift+드래그` 브러시 줌.
  - 키보드 단축키: `W`/`+` 확대, `S`/`-` 축소, `A`/`←` 좌이동, `D`/`→` 우이동, `0` 초기화, `Esc` 인스펙터 닫기 (`input`/`select` 포커스 시 자동 무시).
  - 필터 & 강조: 라우트 필터, **멀티 풀 필터**(2개 이상 풀 존재 시 자동 표시), **`#lease / 라우트` 강조 검색**(비일치 막대 디밍), 경합·OSIV 필터, `POLL_GAP` 토글.

### 3.4 락 경합 그래프 (`/captures/:id/locks`)
- 메타 스트립(폴링 주기, 샘플 수, `POLL_GAP` 구간, 엣지/노드 수) + **데드락 순환 감지 시 경고 배너**.
- **토폴로지 방향 SVG 그래프**: 좌측 Waiter → 우측 Blocker 계층 배치, 고정 크기 화살표(`markerUnits="userSpaceOnUse"`), **Root Blocker 노드 빨간 테두리 + `ROOT BLOCKER` 배지**, 노드 클릭 시 Inspector Drawer 오픈.
- 하단 락 대기 엣지 상세 테이블 + `타임라인 이동` 버튼.

### 3.5 SQL 핫스팟 및 N+1 탐색기 (`/captures/:id/sql`)
- `SQL 정규화 모드` 배지, `전체 SQL` / `N+1 의심` 탭, 정렬(누적 시간/실행 수/P95/N+1 의심), N+1 임계치 조절.
- 긴 SQL은 앞 160자로 접고, 앞부분이 같은 SQL끼리 비교해 서로 다른 부분을 강조한다. 펼치면 전체 SQL을 보여준다. 수집할 때 잘린 SQL은 Fingerprint와 안내를 표시한다.
- 반복 횟수와 N+1 의심을 요청과 Lease 기준으로 나란히 보여준다.
- 행 펼침 시 영향 라우트 및 샘플 Lease 링크(클릭 시 Inspector Drawer 오픈).

### 3.6 전후 비교 (`/compare`)
- Before/After 선택기 + 맞바꾸기 + **Markdown (`.md`) 비교 리포트 다운로드** 버튼.
- 11종 KPI 델타 카드, 배타적 시간 분해 Before/After 병렬 바, 라우트별 성능 변화, SQL Fingerprint 상태별(`IMPROVED`, `REGRESSED`, `REMOVED_IN_TARGET`, `NEW_IN_TARGET`, `UNCHANGED`) 필터링 테이블.

---

## 4. 프론트엔드 기술 아키텍처 (`ui/`)

- **스택**: React 19 + TypeScript + Vite 6 + TanStack Query + React Router + Lucide Icons + 커스텀 CSS 디자인 토큰(`design-tokens.css`, `global.css`) — 무거운 외부 차트·그래프 라이브러리 없이 경량 Canvas 2D 및 자체 토폴로지 SVG로 구성.
- **실시간 스트리밍**: `useLiveCaptureStream.ts` + 고정 크기 `liveRingBuffer.ts` (`seq` 갭 감지 시 `RESYNC` 자동 요청, 지수 백오프 재연결).
- **단위 테스트 (Vitest)**: `format.test.ts`, `liveRingBuffer.test.ts`, `timelineRenderer.test.ts`, `timelineShortcuts.test.ts` (총 12건).
- **배포 통합**: `ui/dist/` 빌드 산출물이 `scree-server` 정적 리소스로 자동 패키징되어 `scree serve` 단일 명령으로 서빙된다.
