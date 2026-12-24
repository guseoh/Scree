# Scree 웹 UI/UX 설계

이 문서는 `scree-ui`(React + TypeScript + Vite)의 디자인 원칙, 시각 언어, 정보 구조(IA), **Live Mode 실시간 스트리밍 UX**, 6개 핵심 화면의 레이아웃과 인터랙션, 그리고 대용량 타임라인 렌더링 전략을 정의한다.

---

## 1. 디자인 원칙과 시각 언어

1. **진단 속도 최우선(Evidence-First)**: 장식보다 수치·시간축·근거 배지를 전면에 둔다. 어느 화면에서든 Lease ID, SQL Fingerprint, Lock Edge를 클릭하면 컨텍스트를 잃지 않고 우측 **Inspector Drawer**로 드릴다운한다.
2. **전역 시맨틱 컬러 일관성**: Overview 도넛/막대, Pool Slot Timeline 구간, Lease 상세, Before-After 비교, Live KPI에서 **같은 원인은 항상 같은 색**을 사용한다.
3. **불확실성의 시각화**: `INCOMPLETE` 캡처, `AMBIGUOUS` 락 매핑, `POLL_GAP`(폴링 공백), `UNKNOWN` 시간 구간은 숨기지 않고 해치 패턴·경고 배지로 명확히 구분한다.

### 색상 토큰 (Dark 기본 + Light 지원)
기존 `assets/brand/`의 다크 슬레이트 + 민트 타임라인 톤을 계승한다.

| 용도 / 카테고리 | 토큰 이름 | Hex (Dark) | 의미 |
| --- | --- | --- | --- |
| 배경 / 표면 | `--bg-canvas` / `--bg-surface` | `#0F1419` / `#161D24` | 장시간 분석에 피로가 적은 다크 슬레이트 |
| 경계 / 보조 텍스트 | `--border-subtle` / `--text-muted` | `#26323D` / `#8B9AA8` | 그리드·타임라인 눈금 |
| `JDBC_EXECUTE` | `--cat-jdbc-exec` | `#2DD4BF` (Mint/Teal) | 실제 SQL 실행 구간 |
| `JDBC_COMMIT_ROLLBACK` | `--cat-jdbc-tx` | `#A78BFA` (Violet) | 커밋·롤백 구간 |
| `JDBC_OTHER` | `--cat-jdbc-other` | `#64748B` (Slate) | `prepareStatement`, `setAutoCommit`, `close` |
| `NON_JDBC_RESIDUAL` | `--cat-residual` | `#FB923C` (Amber-Orange) | 커넥션 점유 중 비-JDBC 작업(외부 I/O·연산·OSIV) |
| `ACQUIRE_WAIT` | `--cat-wait` | `#FACC15` (Yellow) | 커넥션 풀 획득 대기 |
| `LOCK_CONTENTION` / Failure | `--cat-lock` / `--cat-error` | `#F87171` (Coral Red) | MySQL 락 대기 관측·획득 타임아웃·오류 |
| `UNKNOWN` / `POLL_GAP` | `--cat-unknown` | `#475569` + 사선 해치 | 유실·겹침·미관측 공백 |

### 타이포그래피
- UI 본문: `Inter` / `Pretendard`
- 숫자·시간·SQL·ID: `JetBrains Mono` (`font-variant-numeric: tabular-nums` 필수 적용 — 라이브 KPI·표·비교 화면의 자릿수 흔들림 방지)

---

## 2. 정보 구조(IA) 및 글로벌 레이아웃

```text
+-----------------------------------------------------------------------------------+
| [Scree]  Capture: [checkout-before (LIVE ● / COMPLETE) v]  Target: ● Connected    |
|          [ ● Start / ■ Stop ]  [ Export Perfetto ]  [ Dark/Light ]                |
+---------------+---------------------------------------------------+---------------+
| Navigation    | Main Workspace                                    | Inspector     |
|               |                                                   | Drawer        |
| • Capture     |  (Live Mode 또는 선택 뷰 렌더링 영역)                | (선택 시 열림)  |
| • Overview    |                                                   |               |
| • Timeline    |                                                   | Lease #101    |
| • Lock Graph  |                                                   | Tx / Req /    |
| • SQL Hotspot |                                                   | Slices / SQL  |
| • Compare     |                                                   | / Lock 근거    |
+---------------+---------------------------------------------------+---------------+
```

- **상단 글로벌 바**:
  - 현재 선택된 캡처 전환 드롭다운 + 상태 배지(`LIVE ●` / `COMPLETE` / `INCOMPLETE`)
  - 대상 앱 연결 상태(`Connected` / `Disconnected`) + 즉시 `Start / Stop Capture` 토글 버튼 (캡처 중 경과 시간·실시간 이벤트·드롭 카운터 표시)
- **우측 Inspector Drawer (폭 420px, 리사이즈 가능)**:
  - Timeline의 Lease 막대, Lock Graph의 노드/엣지, SQL Hotspot의 샘플 Lease 클릭 시 페이지를 벗어나지 않고 상세 분해와 SQL 목록·락 근거를 확인.

---

## 3. 실시간 Live Mode UX (WebSocket 연동)

캡처가 시작되면 `useLiveCaptureStream` 훅이 `/ws/captures/{captureId}/live`에 자동 연결되어 다음 실시간 UX를 제공한다.

1. **실시간 KPI 스트립 (상단 고정 바)**
   - `Active / Max Pool`, `Observed Events`, `Dropped (0 이상 시 빨간 경고)`, `Recent Acquire P95`, `Recent Lease P95`, `Lock Waits Delta`를 250~500ms 주기로 갱신.
2. **자동 스크롤 라이브 타임라인**
   - 최근 15초~30초 슬라이딩 윈도우를 링 버퍼로 유지해 Canvas 2D 타임라인에 실시간 렌더링.
   - 사용자가 과거 구간을 훑으려 휠/드래그하거나 `Pause Auto-Scroll`을 누르면 스크롤이 멈추고, `Resume Live` 배지를 누르면 다시 최신 시각을 추종한다.
3. **실시간 알림 피드 (Live Alerts Toast / Panel)**
   - 락 경합 급증, N+1 반복 탐지, `EVENT_DROPPED` 경고 발생 시 우측 하단(또는 Live 사이드 영역)에 타임스탬프와 함께 즉시 표시.
4. **종료 시 매끄러운 전환**
   - 서버에서 `CAPTURE_COMPLETED` 수신 시 토스트 알림과 함께 상단 배지가 `LIVE ●` → `COMPLETE`(또는 `INCOMPLETE`)로 전환되고, SQLite WAL 전체 데이터를 기준으로 줌·필터·SQL 집계·Before-After 비교가 즉시 활성화된다.
5. **연결 상태 및 재동기화 표시**
   - WS 일시 단절 시 `Reconnecting...` 배지를 띄우고 재연결 후 `SNAPSHOT`으로 자동 복구한다. `seq` 번호 갭 감지 시에도 자동으로 `RESYNC`를 요청한다.

---

## 4. 6개 핵심 화면 상세 설계

### 4.1 Capture Control & History (`/captures`)
- **상단 컨트롤 패널**:
  - 대상 앱 URL 입력 (`http://127.0.0.1:8080/internal/scree`) 및 연결 테스트
  - 실시간 HikariCP 요약(`Active 8/10`, `Pending 12`) 표시
  - 캡처 옵션: 라벨, 태그, 자동 종료 타이머(예: `30s` / `60s` / 수동 중지), SQL 모드(`NORMALIZED` / `HASH_ONLY` / `OFF`), MySQL 락 폴링 주기(`50ms`)
  - `Start Capture` → `CAPTURING` 중 라이브 KPI 스트립 + 라이브 미니 타임라인 + `Stop & Analyze` 버튼
- **하단 캡처 이력 테이블 (SQLite `capture_runs` 기반)**:
  - 라벨, 시각, 길이, 총 Lease 수, P95 대기/점유, 완전성 배지, 태그 편집, 삭제, Reindex 버튼, **"비교 대상으로 선택"** 체크박스(2개 선택 시 바로 `/compare` 이동).

### 4.2 Overview Dashboard (`/captures/:id/overview`)
- **완전성 배너**: `INCOMPLETE`이거나 `dropped > 0`, `openLeases > 0`인 경우 상단에 명확한 경고 배너 표시.
- **KPI 카드 5종**:
  1. `Peak Active / Max Pool` (예: `10 / 10 (100% Saturated)`)
  2. `Acquire Wait (P50 / P95 / P99)` + 실패 획득 건수
  3. `Lease Duration (P50 / P95 / P99)`
  4. `Lock Wait Observations` (클릭 시 Lock View 이동)
  5. `N+1 / OSIV Suspected Leases` (클릭 시 필터링된 뷰 이동)
- **원인별 시간 비중 바(Attribution Stacked Bar)**:
  - 전체 Lease 점유 시간의 100%를 `JDBC_EXECUTE` / `NON_JDBC_RESIDUAL` / `JDBC_COMMIT_ROLLBACK` / `JDBC_OTHER` / `UNKNOWN`으로 분해.
- **병목 라우트 TOP N 테이블**:
  - 라우트별 요청 수, 요청당 평균 Lease 수, P95 획득 대기, P95 점유 시간, 평균 SQL 수. 클릭 시 Timeline을 해당 라우트로 필터링.

### 4.3 Pool Slot Timeline (`/captures/:id/timeline`)
Scree의 핵심 시그니처 화면이다.

```text
Mode: [● LIVE | Pause Auto-Scroll]   Filter: [Route v] [Only Contended ☐] [Poll Gaps ☑]
Time:   0s          5s          10s         15s         20s         25s         30s
--------+-----------+-----------+-----------+-----------+-----------+-----------+---
Failed  |                  x  x x                                                    |
Acquires|                  (타임아웃 획득 실패 마커)                                     |
--------+-----------+-----------+-----------+-----------+-----------+-----------+---
Conn#42 | [==][/////|===]  [===|//////|==]   ░░░░░   [=========|===]                 |
Conn#38 |   [====|==]    [========|====]     ░░░░░     [==|//////|===]               |
Conn#45 | [======|==]       [==|====]        ░░░░░   [====|==]                       |
--------+-----------+-----------+-----------+-----------+-----------+-----------+---
범례:  [=] JDBC_EXECUTE  [/] NON_JDBC_RESIDUAL  [|] COMMIT/ROLLBACK  [!] Lock Wait  [░] Poll Gap
```

- **렌더링 전략 (성능 보장)**:
  - 수천~수만 개 Lease와 Slice를 DOM으로 그리면 브라우저가 느려지므로, **HTML5 Canvas 2D**로 트랙·막대·락 마커·폴링 공백 밴드를 렌더링하고, 상단 시간축 눈금·호버 툴팁·클릭 히트 테스트만 가벼운 오버레이 레이어로 처리한다.
- **인터랙션**:
  - **라이브 모드**: `LIVE_TICK`으로 들어온 `newLeases`를 클라이언트 링 버퍼에 추가하고 `requestAnimationFrame`으로 부드럽게 갱신.
  - **탐색 모드(종료 후/Pause)**: 마우스 휠 / 드래그 브러시로 구간 확대(Zoom) 시 `GET /api/captures/:id/timeline?fromNanos=...&toNanos=...` 연동(SQLite 시간창 인덱스 조회).
  - Lease 막대 앞에 **얇은 노란색 리드선(Acquire Wait)**을 붙여 "기다린 시간"과 "점유한 시간"을 한눈에 대조.
  - 락 대기가 관측된 시점에는 막대 상단에 붉은 삼각형 마커 표시 + 클릭 시 연결된 Blocker Lease를 하이라이트 선으로 연결.
  - OSIV로 트랜잭션 종료 후 커넥션이 연장된 구간은 `AFTER_COMMIT` 점선 마커로 경계 표시.

### 4.4 Lock Contention View (`/captures/:id/locks`)
- **폴링 상태 요약 바**: 폴링 주기(`50ms`), 총 샘플 수, 실패 샘플 수, 미관측 공백(`POLL_GAP`) 건수.
- **상단: Blocker ↔ Waiter 방향 그래프**:
  - 노드 = `Lease` (또는 `UNMATCHED` 물리 세션), 엣지 = `Waiter → Blocker` 화살표(두께 = 관측 샘플 수, 라벨 = `table.index / lockMode`).
  - `AMBIGUOUS` 매핑은 점선 엣지로 표시해 근거 수준을 구분.
- **하단: 락 경합 상세 테이블**:
  - Waiter Lease/Route, Blocker Lease/Route, 대상 테이블·인덱스·락 모드, 관측 횟수, 관측 시간 범위, 매핑 상태(`MATCHED`/`AMBIGUOUS`/`UNMATCHED`). 행 클릭 시 Timeline의 해당 시각으로 점프 또는 Inspector 열기.

### 4.5 SQL Hotspots & N+1 Explorer (`/captures/:id/sql`)
- **보안 모드 안내 배지**: 현재 캡처의 `sqlFingerprintMode`(`NORMALIZED` / `HASH_ONLY` / `OFF`) 표시.
- **탭 전환**: `All SQL Hotspots` | `N+1 Suspected`
- **집계 테이블**:
  - SQL 종류 배지(`SELECT`/`UPDATE`/`INSERT`), 정규화 템플릿(`sqlTemplate`), 총 호출 수, 총 소요 시간(비중 바), P95, 단일 Lease 최대 반복 횟수, N+1 의심 Lease 수, 영향 라우트.
  - 행 펼침 시 샘플 Lease 링크 목록 제공 → 클릭 시 Inspector Drawer에서 해당 Lease의 전체 실행 흐름 확인.

### 4.6 Before-After Compare View (`/compare?base=...&target=...`)
- **상단 선택기**: `Base (Before)` 캡처 vs `Target (After)` 캡처 선택 + 완전성 경고 비교(한쪽이 `INCOMPLETE`면 비교 주의 배너).
- **KPI Δ 카드**: P95 획득 대기, P95 점유 시간, 실패 획득 수, 락 관측 건수의 변화량과 증감률(개선은 민트/그린, 악화는 코랄/레드).
- **원인별 비중 병렬 비교 차트**: Before vs After의 `JDBC_EXECUTE` / `NON_JDBC_RESIDUAL` / `COMMIT_ROLLBACK` 비율 나란히 표시.
- **라우트별 & SQL별 Diff 테이블**:
  - 라우트별 평균 SQL 수(예: `21.0 → 2.0`), P95 점유 시간 변화.
  - SQL Fingerprint별 `IMPROVED`, `REGRESSED`, `REMOVED_IN_TARGET`, `NEW_IN_TARGET` 배지 필터링.

---

## 5. 프론트엔드 기술 아키텍처 (`scree-ui`)

- **스택**: React 19 + TypeScript + Vite + Tailwind CSS + TanStack Query (서버 상태 캐싱) + React Router
- **실시간 상태 관리**: `useLiveCaptureStream` WebSocket 훅 + 고정 크기 링 버퍼(`liveRingBuffer.ts`)로 장시간 캡처 중에도 브라우저 메모리 증가를 상한선 내로 제어.
- **차트/그래프**:
  - Pool Slot Timeline: 자체 경량 Canvas 2D 컴포넌트 (`TimelineCanvas.tsx`) — 대량 구간 가상화·60fps 줌/패닝 및 라이브 갱신에 최적
  - Overview/Compare 차트: 경량 SVG/Chart 라이브러리 (예: Recharts 또는 ECharts)
  - Lock Graph: 경량 방향 그래프 레이아웃 (예: `@xyflow/react` 또는 Dagre + SVG)
- **빌드 통합**:
  - 개발 시: Vite dev server(`:5173`)에서 `/api`와 `/ws`를 `scree-server(:19420)`로 프록시
  - 배포/실행 시: `scree-ui` 빌드 산출물(`dist/`)을 `scree-server` 정적 리소스로 패키징해 `scree serve` 단일 명령으로 즉시 실행

```text
scree-ui/
  src/
    api/              # 타입드 fetch 클라이언트 + TanStack Query 훅
    ws/               # useLiveCaptureStream.ts, liveRingBuffer.ts (seq 검증·재동기화)
    components/
      layout/         # GlobalTopBar, SidebarNav, InspectorDrawer, LiveKpiStrip
      timeline/       # TimelineCanvas, TimeAxis, LeaseTooltip, PollGapOverlay
      locks/          # LockGraph, LockTable
      sql/            # SqlHotspotTable, SqlTemplateCode
      compare/        # KpiDeltaCard, AttributionDiffChart
      common/         # CompletenessBadge, AttributionPill, DurationText, LiveAlertFeed
    pages/            # CaptureControlPage, OverviewPage, TimelinePage, LocksPage, SqlPage, ComparePage
    styles/           # design-tokens.css (Dark/Light semantic tokens)
    types/            # scree-server REST & WebSocket 응답 TypeScript 타입 정의
```
