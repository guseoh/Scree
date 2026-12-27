import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import type { AttributionCategory } from '../types/scree';

export type Locale = 'ko' | 'en';

const STORAGE_KEY = 'scree.locale';

const ko = {
  // Brand & Top bar
  brandTagline: 'JDBC 프로파일러',
  selectCapturePlaceholder: '캡처를 선택하세요...',
  noCapturesOption: '저장된 캡처 없음',
  targetConnected: '앱 연결됨',
  targetDisconnected: '앱 미연결',
  quickStart: '빠른 캡처',
  stop: '중지',
  perfettoExport: 'Perfetto',
  perfettoUnavailable: '캡처가 완료된 후 Perfetto 내보내기를 사용할 수 있습니다',
  perfettoTooltip: 'Perfetto Trace JSON 다운로드',
  switchToLight: '라이트 모드로 전환',
  switchToDark: '다크 모드로 전환',
  switchLangTitle: 'Switch to English',

  // Sidebar
  navCapture: '캡처 제어',
  navOverview: '개요 대시보드',
  navTimeline: '풀 타임라인',
  navLocks: '락 경합',
  navSql: 'SQL 핫스팟',
  navCompare: '전후 비교',
  navSectionMonitor: '수집 · 제어',
  navSectionAnalyze: '심층 분석',
  navSectionDiff: '성능 검증',
  navNeedsCaptureHint: '선택 필요',

  // Common badges & states
  live: '실시간',
  complete: '완전',
  incomplete: '불완전',
  loading: '불러오는 중...',
  clear: '지우기',
  save: '저장',
  saving: '저장 중...',
  cancel: '취소',
  copy: '복사',
  copied: '복사됨',
  close: '닫기',

  // Empty capture guidance
  noCaptureTitle: '분석할 캡처가 아직 선택되지 않았습니다',
  noCaptureDesc:
    'Spring Boot 앱을 연결해 새 캡처를 시작하거나, 샘플 시나리오(체크아웃 튜닝 전/후)를 1클릭으로 불러와 모든 화면을 바로 체험해 보세요.',
  goCaptureControl: '캡처 제어 화면으로',
  loadDemoBtn: '샘플 시나리오 불러오기 (Before / After)',
  loadingDemo: '샘플 생성 중...',

  // Capture Control Page
  capturePageTitle: '캡처 제어 및 이력',
  capturePageSubtitle:
    '로컬 Spring Boot 앱의 커넥션 풀 캡처를 시작·중지하고 SQLite WAL에 저장된 이력을 탐색합니다.',
  compareSelectedBtn: (n: number) => `선택 항목 비교 (${n})`,

  // Onboarding Hero
  onboardingBadge: '빠른 시작',
  onboardingTitle: '연결된 Spring Boot 앱 없이도 바로 체험할 수 있습니다',
  onboardingDesc:
    '실제 체크아웃 부하 테스트 시나리오(InnoDB 행 락 경합 · JPA N+1 · OSIV 연장 · 외부 I/O 지연 → 최적화 후) 샘플 캡처 2건을 SQLite WAL에 즉시 적재합니다.',
  step1Title: '1. Starter 연결',
  step1Desc: '로컬 프로파일에 scree.control.enabled=true 설정 후 앱 실행',
  step2Title: '2. 부하 중 Start',
  step2Desc: '부하 테스트 피크 구간에서 30~60초 단기 캡처 및 실시간 관찰',
  step3Title: '3. 병목 원인 진단',
  step3Desc: '타임라인·락 그래프·N+1·전후 비교로 튜닝 효과 정량 검증',
  showSetupSnippet: 'Spring Boot 설정 예시 보기',
  hideSetupSnippet: '설정 예시 접기',
  copySnippet: '설정 복사',

  // Target Config Card
  targetCardTitle: '대상 Spring Boot 앱 연결',
  connectedWith: (app: string) => `연결됨 · ${app}`,
  disconnectedBadge: '미연결',
  saveAndTest: '저장 및 연결 테스트',
  testingConn: '테스트 중...',
  targetUrlPlaceholder: 'http://127.0.0.1:8080/internal/scree',
  stateLabel: '캡처 상태',
  poolLabel: '커넥션 풀',
  activeMaxLabel: '활성 / 최대 풀',
  pendingThreadsLabel: '대기 스레드',
  offlineHelp:
    '대상 앱이 아직 실행되지 않았거나 제어 API(scree.control.enabled=true)가 꺼져 있습니다. 앱을 기동한 뒤 [저장 및 연결 테스트]를 누르세요.',

  // Capture Launcher Card
  launcherTitle: '새 캡처 세션 시작',
  labelField: '캡처 라벨',
  tagsField: '태그 (쉼표 구분)',
  durationField: '자동 종료 시간',
  dur30: '30초',
  dur60: '60초',
  dur120: '120초',
  durManual: '수동 종료',
  sqlModeField: 'SQL 정규화 모드',
  sqlModeNorm: 'NORMALIZED · 템플릿+해시',
  sqlModeHash: 'HASH_ONLY · 해시만',
  sqlModeOff: 'OFF · 수집 안 함',
  lockPollField: 'MySQL 락 폴링 (ms)',
  startCaptureBtn: '캡처 시작',
  stopAndAnalyzeBtn: '캡처 중지 및 분석',
  launcherOfflineHint: '대상 Spring Boot 앱이 연결되면 [캡처 시작] 버튼이 활성화됩니다.',
  launcherReadyHint: '연결 준비 완료 · 버튼 클릭 즉시 라이브 스트리밍이 시작됩니다.',

  // Live Mini Timeline & Strip
  liveMiniTimeline: (id: string) => `실시간 미니 타임라인 (${id})`,
  openFullTimeline: '전체 타임라인 보기',
  liveStream: '실시간 스트림',
  reconnecting: '재연결 중...',
  elapsedLabel: '경과 시간',
  observedLabel: '관측 이벤트',
  droppedLabel: '드롭',
  recentAcqP95: '최근 획득 P95',
  recentLeaseP95: '최근 점유 P95',
  lockWaitsDelta: '락 대기 Δ',
  liveAlertsTitle: (n: number) => `실시간 알림 (${n})`,

  // Capture History Table
  historyTitle: (n: number) => `캡처 이력 (${n})`,
  filterLabelPlaceholder: '라벨 검색...',
  filterTagPlaceholder: '태그 검색...',
  historyEmptyTitle: '저장된 캡처 이력이 없습니다',
  historyEmptyDesc: '상단에서 새 캡처를 시작하거나 [샘플 시나리오 불러오기]로 바로 분석 화면을 확인해 보세요.',
  colCmp: '비교',
  colLabelId: '라벨 / ID',
  colStatus: '상태',
  colDuration: '소요 시간',
  colEventsDrop: '이벤트 (드롭)',
  colPool: '풀 (최대)',
  colSqlMode: 'SQL 모드',
  colActions: '작업',
  actionOpen: '분석 열기',
  actionEdit: '라벨·태그 수정',
  actionReindex: 'events.jsonl 재인덱싱',
  actionDelete: '캡처 삭제',
  confirmDelete: (label: string) => `"${label}" 캡처와 로컬 이벤트 파일을 삭제하시겠습니까?`,

  // Overview Page
  overviewSubtitle: '커넥션 풀 포화도, 획득 대기·점유 지연, 100% 배타적 원인 분해 및 병목 라우트를 요약합니다.',
  completenessCaution: '완전성 주의:',
  kpiPeakPool: '최대 동시 점유 / 풀 크기',
  kpiSaturated: (pct: number, sessions: number) => `포화도 ${pct}% · 물리 세션 ${sessions}개`,
  kpiPhysicalOnly: (sessions: number) => `물리 세션 ${sessions}개 관측`,
  kpiAcquireWait: '커넥션 획득 대기 (P95)',
  kpiLeaseDuration: '커넥션 점유 시간 (P95)',
  kpiFailLabel: '실패',
  kpiLeasesUnit: (n: number) => `총 ${n}개 Lease`,
  kpiLockWaits: 'MySQL 락 대기 관측',
  kpiOpenLocks: '클릭하여 락 경합 그래프 열기 →',
  kpiNPlusOneOsiv: 'N+1 / OSIV 의심 Lease',
  kpiOpenSql: '클릭하여 SQL 핫스팟 열기 →',
  attributionTitle: '배타적 Lease 시간 분해 (합계 100%)',
  attributionNote: '중복 계상 없음 · 락 대기는 독립 근거로 보존되며 SQL 시간에서 차감하지 않습니다.',
  colCategory: '원인 분류',
  colTotalTime: '누적 시간',
  colShare: '비중',
  topRoutesTitle: (n: number) => `주요 병목 라우트 (${n})`,
  noRoutesMsg: '이 캡처에는 HTTP 라우트 매핑 데이터가 기록되지 않았습니다.',
  colRoute: 'HTTP 라우트',
  colRequests: '요청 수',
  colAvgLeasesReq: '요청당 Lease',
  colP95Wait: 'P95 획득 대기',
  colP95Hold: 'P95 점유 시간',
  colAvgSqlLease: 'Lease당 SQL',
  colAvgSqlRequest: '요청당 SQL',
  insightTitle: '핵심 진단 요약',
  insightLock: (n: number) => `InnoDB 락 대기가 ${n}건 관측되었습니다. 락 경합 탭에서 Blocker Lease를 확인하세요.`,
  insightNPlusOne: (n: number) => `동일 SQL 반복(N+1 의심) Lease가 ${n}건 감지되었습니다. JOIN FETCH / 배치 조회를 검토하세요.`,
  insightOsiv: (n: number) => `트랜잭션 커밋 후 커넥션을 유지한 OSIV 연장 Lease가 ${n}건 감지되었습니다.`,
  insightResidual: (pct: string) => `비-JDBC 잔여 시간 비중이 ${pct}입니다. 트랜잭션 내부 외부 I/O 또는 직렬화 지연을 점검하세요.`,
  insightHealthy: '심각한 락 경합·N+1·OSIV 연장 징후가 관측되지 않았습니다.',

  // Timeline Page
  timelineTitle: '커넥션 풀 슬롯 타임라인',
  timelineSubtitle: '물리 MySQL 세션별 Lease와 내부 구간을 Canvas 2D로 시각화 · 휠 줌 · 드래그 이동 · Shift+드래그 구간 확대',
  windowLabel: '시간창',
  pauseAutoScroll: '자동 스크롤 일시정지',
  resumeLive: '실시간 추적 재개',
  allRoutes: '전체 라우트',
  onlyContended: '경합·OSIV만 보기',
  pollGapsToggle: 'POLL_GAP 표시',
  zoomIn: '확대',
  zoomOut: '축소',
  resetZoom: '초기화',
  truncatedWarn: '시간창 내 Lease가 2,000건으로 제한되었습니다. 구간을 확대하거나 라우트를 필터링하세요.',
  legendWait: '획득 대기',
  legendExec: 'JDBC 실행',
  legendExtIo: '외부 HTTP I/O',
  legendResidual: '비-JDBC 잔여',
  legendTx: '커밋/롤백 (점선: OSIV)',
  legendOther: '기타 JDBC',
  legendLock: '락 대기 ▲ / 획득 실패 ✕',
  timelineClickHint: '막대를 클릭하면 우측 Lease 인스펙터가 열립니다.',

  // Locks Page
  locksTitle: 'MySQL 락 경합 그래프 및 상세',
  locksSubtitle: 'Performance Schema의 Blocker ↔ Waiter 관계를 PROCESSLIST_ID와 시간창으로 매핑합니다.',
  kpiLockPolling: '락 폴링 상태',
  enabled: '활성',
  disabled: '비활성',
  pollIntervalSub: (ms: number | null) => `주기: ${ms ?? '—'} ms`,
  kpiPollSamples: '폴링 샘플 수',
  failedSamplesSub: (n: number) => `실패: ${n}건`,
  kpiPollGaps: 'POLL_GAP 미관측 공백',
  pollGapsSub: '폴링 누락 구간을 숨기지 않고 표기',
  kpiAggEdges: '집계된 락 경합 엣지',
  nodesSub: (n: number) => `노드 ${n}개`,
  pollGapBannerTitle: 'POLL_GAP 감지됨:',
  lockGraphTitle: 'Blocker ↔ Waiter 의존 그래프',
  lockGraphLegend: '실선 = MATCHED · 점선 = AMBIGUOUS · 선 두께 = 관측 샘플 수 · 노드 클릭 시 인스펙터 오픈',
  noLocksMsg: '이 캡처에서는 MySQL 락 대기가 관측되지 않았습니다.',
  lockTableTitle: '락 대기 엣지 상세 목록',
  colWaiter: '대기 세션 (Waiter)',
  colBlocker: '차단 세션 (Blocker)',
  colLockTarget: '테이블 / 인덱스 / 모드',
  colSamples: '샘플 수',
  colObservedWin: '관측 구간',
  jumpTimeline: '타임라인 이동',

  // SQL Page
  sqlTitle: 'SQL 핫스팟 및 N+1 탐색기',
  sqlSubtitle: '리터럴을 마스킹한 정규화 SQL Fingerprint 기준으로 실행 횟수·지연·반복 호출을 집계합니다.',
  sqlModeBadge: (mode: string) => `모드: ${mode}`,
  tabAllSql: (n: number) => `전체 SQL (${n})`,
  tabNPlusOne: (n: number) => `N+1 의심 (${n})`,
  sortLabel: '정렬:',
  sortTotalTime: '누적 시간순',
  sortCount: '실행 횟수순',
  sortP95: 'P95 지연순',
  sortNPlusOne: 'N+1 의심순',
  thresholdLabel: 'N+1 임계치:',
  noSqlMsg: '조건에 일치하는 SQL Fingerprint가 없습니다.',
  colKind: '유형',
  colTemplate: '정규화 SQL 템플릿',
  colCount: '실행 수',
  colMaxLease: '최대 반복/Lease',
  colMaxRequest: '최대 반복/요청',
  colNPlusOneLeases: 'N+1 의심 Lease',
  colNPlusOneRequests: 'N+1 의심 요청',
  sqlShowFull: '전체 SQL 보기',
  sqlCollapse: '접기',
  sqlDiffHint: '앞부분이 같은 다른 SQL과 다른 부분',
  sqlTruncatedShort: '잘린 SQL',
  sqlTruncatedNote: (n: number) =>
    `수집할 때 ${n.toLocaleString()}자에서 잘렸을 수 있습니다. Fingerprint는 전체 SQL로 계산하므로 서로 다른 SQL은 값이 다릅니다.`,
  badgePostTxIdle: '커밋 후 유휴',
  connWarningsTitle: (n: number) => `커넥션 사용 경고 (${n})`,
  colPattern: '유형',
  colWarningDetail: '내용',
  colSample: '사례',
  connWarning: {
    CONCURRENT_LEASES: {
      label: '동시 점유',
      hint: '한 요청이 같은 풀의 커넥션을 둘 이상 동시에 쥡니다. 동시 요청이 몰리면 서로를 기다리다 풀이 막힐 수 있습니다. REQUIRES_NEW 같은 중첩 트랜잭션을 확인하세요.',
      detail: (max: number, pool: number | null) =>
        `한 요청이 최대 ${max}개 동시 점유${pool ? ` · 풀 최대 ${pool}개` : ''}`,
    },
    EXTERNAL_IO_IN_TX: {
      label: '트랜잭션 안 외부 호출',
      hint: '외부 응답을 기다리는 동안 커넥션을 쥐고 있습니다. 호출을 트랜잭션 밖으로 옮길 수 있는지 확인하세요.',
      detail: (target: string, calls: number, ms: string) => `${target} ${calls}회 · 합계 ${ms}`,
    },
    REPEATED_ACQUIRE: {
      label: '반복 획득',
      hint: '한 요청이 커넥션을 5번 이상 빌리고 반납합니다. 트랜잭션 없이 조회를 나눠 실행하는지 확인하세요.',
      detail: (max: number) => `한 요청이 최대 ${max}번 획득`,
    },
  },
  captureWarning: {
    MISSING_CAPTURE_END: () => '캡처가 정상 종료되지 않음',
    EVENTS_DROPPED: (n: string) => `버퍼가 가득 차 이벤트 ${n}건을 버림`,
    OPEN_LEASES_AT_END: (n: string) => `종료 시점에 반납되지 않은 Lease ${n}개`,
    WRITER_FAILED: () => '캡처 파일 쓰기 실패',
    DRAIN_TIMED_OUT: () => '종료 시 남은 이벤트를 다 쓰지 못함',
    OVERLAPPING_EVENTS: () => '한 Lease 안에서 겹친 이벤트 있음',
    OBSERVATION_FAILED: (n: string) => `Scree 측정 오류로 관측 ${n}건을 잃음(앱에는 영향 없음)`,
    SQL_ANALYSIS_FAILED: (n: string) => `SQL ${n}건을 분석하지 못해 SQL 화면에서 빠짐(실행 시간은 기록됨)`,
  } as Record<string, (n: string) => string>,
  postTxIdleHint: '커밋·롤백 뒤 SQL 없이 5ms 이상 커넥션을 쥐고 있었습니다. OSIV로 세지 않습니다.',
  affectedRoutes: '영향 라우트:',
  sampleLeases: '샘플 Lease:',

  // Compare Page
  compareTitle: 'Before-After 정량 비교',
  compareSubtitle: '튜닝 전후 두 캡처의 풀 경합, 배타적 시간 비중, 라우트 및 SQL 증감(Δ)을 대조합니다.',
  baseSelectLabel: '기준 캡처 (Before)',
  targetSelectLabel: '대상 캡처 (After)',
  swapBtn: '전/후 맞바꾸기',
  selectBaseOption: '기준 캡처 선택...',
  selectTargetOption: '대상 캡처 선택...',
  needTwoCaptures: '비교하려면 최소 2개 이상의 캡처가 필요합니다. 캡처를 추가하거나 샘플 시나리오를 불러오세요.',
  selfCompareWarn: '서로 다른 두 캡처를 선택해 주세요.',
  computingDiff: '비교 리포트를 계산 중입니다...',
  compareCaution: (b: string, t: string) => `기준(${b}) 또는 대상(${t}) 캡처가 불완전 상태입니다. 수치를 주의해서 해석하세요.`,
  deltaAcqWait: 'P95 획득 대기',
  deltaLeaseHold: 'P95 점유 시간',
  deltaFailedAcq: '획득 실패',
  deltaLockObs: '락 대기 관측',
  deltaNPlusOne: 'N+1 의심 Lease',
  deltaNPlusOneRequests: 'N+1 의심 요청',
  deltaOsiv: 'OSIV 연장 Lease',
  deltaPostTxIdle: '커밋 후 유휴 점유',
  deltaConcurrentLeases: '커넥션 동시 점유 요청',
  deltaExternalIoInTx: '트랜잭션 안 외부 호출',
  deltaRepeatedAcquire: '커넥션 반복 획득 요청',
  attrCompareTitle: '배타적 시간 분해 비중 비교',
  routeDiffTitle: '라우트별 성능 변화',
  noRouteDiff: '두 캡처 모두에 기록된 HTTP 라우트가 없습니다.',
  colP95LeaseDiff: 'P95 점유 (전 → 후)',
  colAvgSqlDiff: 'Lease당 SQL (전 → 후)',
  colAvgSqlReqDiff: '요청당 SQL (전 → 후)',
  sqlDiffTitle: (n: number) => `SQL Fingerprint 변화 (${n})`,
  allStatuses: '전체 상태',
  noSqlDiffMatch: '선택한 필터에 해당하는 SQL 변화가 없습니다.',
  colCountDiff: '실행 수 (전 → 후)',
  colTimeDiff: '누적 시간 (전 → 후)',

  // Inspector Drawer
  inspectorLiveNote: '실시간 캡처가 진행 중입니다. 캡처 종료 후 전체 SQL 호출·락 근거·구간 분해가 자동으로 로드됩니다.',
  sumExact: '합계 정확 일치',
  sumMismatch: '합계 불일치',
  txLabel: (id: number) => `트랜잭션 #${id}`,
  slicesTitle: (n: number) => `배타적 시간 구간 (${n})`,
  showFirst30: '상위 30개만 보기',
  showAllSlices: (n: number) => `전체 보기 (${n})`,
  colStart: '시작',
  lockEvidenceTitle: (n: number) => `연관 락 대기 근거 (${n})`,
  jdbcOpsTitle: (n: number) => `JDBC 호출 목록 (${n})`,
  colMethod: '메서드',
  colSqlInfo: 'SQL / 결과',

  // Toasts
  toastTargetConnected: (app: string) => `대상 앱(${app})에 연결되었습니다.`,
  toastTargetOffline: '설정을 저장했지만 대상 앱에 아직 연결되지 않았습니다.',
  toastCaptureStarted: (id: string) => `캡처(${id.slice(0, 15)})를 시작했습니다.`,
  toastCaptureStopped: '캡처를 중지하고 SQLite에 분석 결과를 저장했습니다.',
  toastDemoLoaded: '체크아웃 Before/After 샘플 캡처 2건을 불러왔습니다.',
  toastSavedMeta: '캡처 라벨과 태그를 저장했습니다.',
  toastReindexed: (leases: number) => `재인덱싱 완료 (${leases}개 Lease)`,
  toastDeleted: '캡처를 삭제했습니다.',
  toastCopied: '클립보드에 복사했습니다.',
} as const;

const en: Record<keyof typeof ko, unknown> = {
  brandTagline: 'JDBC Profiler',
  selectCapturePlaceholder: 'Select a capture...',
  noCapturesOption: 'No captures yet',
  targetConnected: 'App Connected',
  targetDisconnected: 'App Offline',
  quickStart: 'Quick Start',
  stop: 'Stop',
  perfettoExport: 'Perfetto',
  perfettoUnavailable: 'Perfetto export is available after the capture finishes',
  perfettoTooltip: 'Download Perfetto Trace JSON',
  switchToLight: 'Switch to light theme',
  switchToDark: 'Switch to dark theme',
  switchLangTitle: '한국어로 전환',

  navCapture: 'Capture',
  navOverview: 'Overview',
  navTimeline: 'Pool Timeline',
  navLocks: 'Lock Graph',
  navSql: 'SQL Hotspots',
  navCompare: 'Compare',
  navSectionMonitor: 'Capture',
  navSectionAnalyze: 'Analyze',
  navSectionDiff: 'Validate',
  navNeedsCaptureHint: 'Empty',

  live: 'LIVE',
  complete: 'COMPLETE',
  incomplete: 'INCOMPLETE',
  loading: 'Loading...',
  clear: 'Clear',
  save: 'Save',
  saving: 'Saving...',
  cancel: 'Cancel',
  copy: 'Copy',
  copied: 'Copied',
  close: 'Close',

  noCaptureTitle: 'No capture selected yet',
  noCaptureDesc:
    'Connect a local Spring Boot app to start profiling, or load our 1-click Checkout Before/After demo captures to explore every view immediately.',
  goCaptureControl: 'Go to Capture Control',
  loadDemoBtn: 'Load Demo Scenario (Before / After)',
  loadingDemo: 'Seeding demo...',

  capturePageTitle: 'Capture Control & History',
  capturePageSubtitle:
    'Control local Spring Boot capture sessions and explore historical runs indexed in SQLite WAL.',
  compareSelectedBtn: (n: number) => `Compare Selected (${n})`,

  onboardingBadge: 'Quick Start',
  onboardingTitle: 'Explore all 6 profiler views without a running Spring Boot app',
  onboardingDesc:
    'Seed two realistic Checkout load-test captures (InnoDB row lock contention, JPA N+1, OSIV leak, external I/O in TX vs optimized run) straight into SQLite WAL.',
  step1Title: '1. Attach Starter',
  step1Desc: 'Enable scree.control.enabled=true in your local Spring profile',
  step2Title: '2. Capture Peak Load',
  step2Desc: 'Start a 30–60s capture window with live WebSocket streaming',
  step3Title: '3. Diagnose & Compare',
  step3Desc: 'Pinpoint lock blockers, N+1, OSIV, and verify Before-After deltas',
  showSetupSnippet: 'Show Spring Boot setup',
  hideSetupSnippet: 'Hide setup snippet',
  copySnippet: 'Copy snippet',

  targetCardTitle: 'Target Application Connection',
  connectedWith: (app: string) => `Connected · ${app}`,
  disconnectedBadge: 'Disconnected',
  saveAndTest: 'Save & Test',
  testingConn: 'Testing...',
  targetUrlPlaceholder: 'http://127.0.0.1:8080/internal/scree',
  stateLabel: 'State',
  poolLabel: 'Pool',
  activeMaxLabel: 'Active / Max',
  pendingThreadsLabel: 'Pending Threads',
  offlineHelp:
    'Target app is offline or scree.control.enabled is false. Start your local Spring Boot app and click Save & Test.',

  launcherTitle: 'New Capture Session',
  labelField: 'Label',
  tagsField: 'Tags (comma separated)',
  durationField: 'Auto-stop Duration',
  dur30: '30 seconds',
  dur60: '60 seconds',
  dur120: '120 seconds',
  durManual: 'Manual stop',
  sqlModeField: 'SQL Fingerprint Mode',
  sqlModeNorm: 'NORMALIZED · template + hash',
  sqlModeHash: 'HASH_ONLY · hash only',
  sqlModeOff: 'OFF · disabled',
  lockPollField: 'MySQL Lock Poll (ms)',
  startCaptureBtn: 'Start Capture',
  stopAndAnalyzeBtn: 'Stop & Analyze',
  launcherOfflineHint: 'Start Capture enables automatically once a target Spring Boot app is connected.',
  launcherReadyHint: 'Target ready · Live WebSocket timeline starts immediately upon capture.',

  liveMiniTimeline: (id: string) => `Live Mini Timeline (${id})`,
  openFullTimeline: 'Full Timeline',
  liveStream: 'LIVE STREAM',
  reconnecting: 'Reconnecting...',
  elapsedLabel: 'Elapsed',
  observedLabel: 'Observed',
  droppedLabel: 'Dropped',
  recentAcqP95: 'Recent Acquire P95',
  recentLeaseP95: 'Recent Lease P95',
  lockWaitsDelta: 'Lock Waits Δ',
  liveAlertsTitle: (n: number) => `Live Alerts (${n})`,

  historyTitle: (n: number) => `Capture History (${n})`,
  filterLabelPlaceholder: 'Filter label...',
  filterTagPlaceholder: 'Filter tag...',
  historyEmptyTitle: 'No captures stored yet',
  historyEmptyDesc: 'Start a capture above or load the Demo Scenario to explore Timeline, Locks, SQL, and Compare.',
  colCmp: 'Cmp',
  colLabelId: 'Label / ID',
  colStatus: 'Status',
  colDuration: 'Duration',
  colEventsDrop: 'Events (Drop)',
  colPool: 'Pool',
  colSqlMode: 'SQL Mode',
  colActions: 'Actions',
  actionOpen: 'Open analysis',
  actionEdit: 'Edit label & tags',
  actionReindex: 'Reindex from events.jsonl',
  actionDelete: 'Delete capture',
  confirmDelete: (label: string) => `Delete capture "${label}" and its local events?`,

  overviewSubtitle: 'Pool saturation, acquire/hold percentiles, 100% exclusive attribution, and top bottleneck routes.',
  completenessCaution: 'Completeness Caution:',
  kpiPeakPool: 'Peak Active / Max Pool',
  kpiSaturated: (pct: number, sessions: number) => `${pct}% saturated · ${sessions} physical sessions`,
  kpiPhysicalOnly: (sessions: number) => `${sessions} physical sessions observed`,
  kpiAcquireWait: 'Acquire Wait (P95)',
  kpiLeaseDuration: 'Lease Duration (P95)',
  kpiFailLabel: 'Fail',
  kpiLeasesUnit: (n: number) => `${n} total leases`,
  kpiLockWaits: 'Lock Wait Observations',
  kpiOpenLocks: 'Click to open Lock Graph →',
  kpiNPlusOneOsiv: 'N+1 / OSIV Suspected',
  kpiOpenSql: 'Click to inspect SQL Hotspots →',
  attributionTitle: 'Exclusive Lease Time Attribution (100%)',
  attributionNote: 'No double counting · Lock wait is independent evidence, never subtracted from SQL.',
  colCategory: 'Category',
  colTotalTime: 'Total Time',
  colShare: 'Share',
  topRoutesTitle: (n: number) => `Top Bottleneck Routes (${n})`,
  noRoutesMsg: 'No HTTP route attribution recorded for this capture.',
  colRoute: 'HTTP Route',
  colRequests: 'Requests',
  colAvgLeasesReq: 'Leases / Req',
  colP95Wait: 'P95 Acquire Wait',
  colP95Hold: 'P95 Lease Hold',
  colAvgSqlLease: 'SQL / Lease',
  colAvgSqlRequest: 'SQL / Request',
  insightTitle: 'Diagnostic Highlights',
  insightLock: (n: number) => `${n} InnoDB lock wait observations detected. Inspect the Blocker lease in Lock Graph.`,
  insightNPlusOne: (n: number) => `${n} lease(s) show repeated SQL (N+1 suspected). Consider JOIN FETCH or batching.`,
  insightOsiv: (n: number) => `${n} lease(s) remained open past transaction commit (OSIV extension).`,
  insightResidual: (pct: string) => `Non-JDBC residual accounts for ${pct} of lease time. Check external I/O inside @Transactional.`,
  insightHealthy: 'No severe lock contention, N+1, or OSIV extension detected in this capture.',

  timelineTitle: 'Pool Slot Timeline',
  timelineSubtitle: 'Canvas 2D physical connection lanes · Wheel to zoom · Drag to pan · Shift+Drag to brush zoom',
  windowLabel: 'Window',
  pauseAutoScroll: 'Pause Auto-Scroll',
  resumeLive: 'Resume Live',
  allRoutes: 'All Routes',
  onlyContended: 'Contended / OSIV only',
  pollGapsToggle: 'Poll Gaps',
  zoomIn: 'Zoom In',
  zoomOut: 'Zoom Out',
  resetZoom: 'Reset',
  truncatedWarn: 'Window truncated to 2,000 leases. Zoom in or filter by route to inspect every slice.',
  legendWait: 'Acquire Wait',
  legendExec: 'JDBC Execute',
  legendExtIo: 'External HTTP I/O',
  legendResidual: 'Non-JDBC Residual',
  legendTx: 'Commit / Rollback (dashed: OSIV)',
  legendOther: 'JDBC Other',
  legendLock: 'Lock Wait ▲ / Failed ✕',
  timelineClickHint: 'Click any lease bar to open the Lease Inspector drawer.',

  locksTitle: 'Lock Contention Graph & Table',
  locksSubtitle: 'MySQL Performance Schema Blocker ↔ Waiter observations mapped by PROCESSLIST_ID & time window.',
  kpiLockPolling: 'Lock Polling',
  enabled: 'ENABLED',
  disabled: 'DISABLED',
  pollIntervalSub: (ms: number | null) => `Interval: ${ms ?? '—'} ms`,
  kpiPollSamples: 'Poll Samples',
  failedSamplesSub: (n: number) => `Failed: ${n}`,
  kpiPollGaps: 'POLL_GAP Blind Spots',
  pollGapsSub: 'Unobserved polling gaps shown honestly',
  kpiAggEdges: 'Aggregated Edges',
  nodesSub: (n: number) => `${n} nodes`,
  pollGapBannerTitle: 'POLL_GAP detected:',
  lockGraphTitle: 'Blocker ↔ Waiter Dependency Graph',
  lockGraphLegend: 'Solid = MATCHED · Dashed = AMBIGUOUS · Width = samples · Click node to inspect lease',
  noLocksMsg: 'No MySQL lock wait observations recorded in this capture.',
  lockTableTitle: 'Lock Wait Edge Details',
  colWaiter: 'Waiter',
  colBlocker: 'Blocker',
  colLockTarget: 'Table / Index / Mode',
  colSamples: 'Samples',
  colObservedWin: 'Observed Window',
  jumpTimeline: 'Jump Timeline',

  sqlTitle: 'SQL Hotspots & N+1 Explorer',
  sqlSubtitle: 'Normalized SQL fingerprints aggregated per capture without exposing literal values.',
  sqlModeBadge: (mode: string) => `Mode: ${mode}`,
  tabAllSql: (n: number) => `All SQL (${n})`,
  tabNPlusOne: (n: number) => `N+1 Suspected (${n})`,
  sortLabel: 'Sort:',
  sortTotalTime: 'Total Time',
  sortCount: 'Execution Count',
  sortP95: 'P95 Latency',
  sortNPlusOne: 'N+1 Suspected',
  thresholdLabel: 'N+1 Threshold:',
  noSqlMsg: 'No matching SQL fingerprints found.',
  colKind: 'Kind',
  colTemplate: 'Normalized SQL Template',
  colCount: 'Count',
  colMaxLease: 'Max / Lease',
  colMaxRequest: 'Max / Request',
  colNPlusOneLeases: 'N+1 Leases',
  colNPlusOneRequests: 'N+1 Requests',
  sqlShowFull: 'Show full SQL',
  sqlCollapse: 'Collapse',
  sqlDiffHint: 'Differs from other SQL that starts the same way',
  sqlTruncatedShort: 'Cut SQL',
  sqlTruncatedNote: (n: number) =>
    `This SQL may have been cut at ${n.toLocaleString()} characters while recording. Fingerprints use the full SQL, so different statements still have different values.`,
  badgePostTxIdle: 'IDLE AFTER TX',
  connWarningsTitle: (n: number) => `Connection Usage Warnings (${n})`,
  colPattern: 'Pattern',
  colWarningDetail: 'Detail',
  colSample: 'Sample',
  connWarning: {
    CONCURRENT_LEASES: {
      label: 'Held at once',
      hint: 'One request holds two or more connections of the same pool. Under load such requests can wait for each other and exhaust the pool. Check nested transactions such as REQUIRES_NEW.',
      detail: (max: number, pool: number | null) =>
        `Up to ${max} at once in one request${pool ? ` · pool max ${pool}` : ''}`,
    },
    EXTERNAL_IO_IN_TX: {
      label: 'External call in TX',
      hint: 'The connection is held while waiting for a remote response. Check whether the call can move outside the transaction.',
      detail: (target: string, calls: number, ms: string) => `${target} ×${calls} · ${ms} total`,
    },
    REPEATED_ACQUIRE: {
      label: 'Borrowed repeatedly',
      hint: 'One request borrows and returns a connection 5 or more times. Check whether queries run one by one without a transaction.',
      detail: (max: number) => `Up to ${max} acquisitions in one request`,
    },
  },
  captureWarning: {
    MISSING_CAPTURE_END: () => 'capture did not end normally',
    EVENTS_DROPPED: (n: string) => `${n} events dropped because the buffer was full`,
    OPEN_LEASES_AT_END: (n: string) => `${n} leases not returned at the end`,
    WRITER_FAILED: () => 'writing the capture file failed',
    DRAIN_TIMED_OUT: () => 'remaining events were not written in time',
    OVERLAPPING_EVENTS: () => 'overlapping events inside one lease',
    OBSERVATION_FAILED: (n: string) => `${n} observations lost to a Scree measurement error (application unaffected)`,
    SQL_ANALYSIS_FAILED: (n: string) => `${n} statements could not be analyzed and are missing from the SQL page (timing is kept)`,
  } as Record<string, (n: string) => string>,
  postTxIdleHint: 'Held for 5ms or more after commit or rollback without running SQL. Not counted as OSIV.',
  affectedRoutes: 'Affected Routes:',
  sampleLeases: 'Sample Leases:',

  compareTitle: 'Before-After Compare',
  compareSubtitle: 'Quantitative diff across pool contention, exclusive attribution, routes, and SQL fingerprints.',
  baseSelectLabel: 'Base (Before)',
  targetSelectLabel: 'Target (After)',
  swapBtn: 'Swap',
  selectBaseOption: 'Select base capture...',
  selectTargetOption: 'Select target capture...',
  needTwoCaptures: 'At least two captures are required. Record another capture or load the Demo Scenario.',
  selfCompareWarn: 'Please select two different captures for Base and Target.',
  computingDiff: 'Computing comparison diff...',
  compareCaution: (b: string, t: string) => `Base (${b}) or Target (${t}) is incomplete. Interpret metrics cautiously.`,
  deltaAcqWait: 'P95 Acquire Wait',
  deltaLeaseHold: 'P95 Lease Hold',
  deltaFailedAcq: 'Failed Acquires',
  deltaLockObs: 'Lock Observations',
  deltaNPlusOne: 'N+1 Leases',
  deltaNPlusOneRequests: 'N+1 Requests',
  deltaOsiv: 'OSIV Leases',
  deltaPostTxIdle: 'Idle Holds After TX',
  deltaConcurrentLeases: 'Requests Holding Several',
  deltaExternalIoInTx: 'External Calls in TX',
  deltaRepeatedAcquire: 'Requests Borrowing Repeatedly',
  attrCompareTitle: 'Attribution Breakdown Comparison',
  routeDiffTitle: 'Route Performance Diff',
  noRouteDiff: 'No HTTP routes recorded across either capture.',
  colP95LeaseDiff: 'P95 Lease (Base → Target)',
  colAvgSqlDiff: 'Avg SQL / Lease (Base → Target)',
  colAvgSqlReqDiff: 'SQL / Request (Base → Target)',
  sqlDiffTitle: (n: number) => `SQL Fingerprint Diff (${n})`,
  allStatuses: 'All Statuses',
  noSqlDiffMatch: 'No SQL fingerprint diffs match the selected status filter.',
  colCountDiff: 'Count (Base → Target)',
  colTimeDiff: 'Total Time (Base → Target)',

  inspectorLiveNote: 'Live capture is still running. Full SQL operations, lock evidence, and slice attribution load once stopped.',
  sumExact: 'Sum Exact',
  sumMismatch: 'Sum Mismatch',
  txLabel: (id: number) => `Transaction #${id}`,
  slicesTitle: (n: number) => `Exclusive Attribution Slices (${n})`,
  showFirst30: 'Show first 30',
  showAllSlices: (n: number) => `Show all (${n})`,
  colStart: 'Start',
  lockEvidenceTitle: (n: number) => `Lock Wait Evidence (${n})`,
  jdbcOpsTitle: (n: number) => `JDBC Operations (${n})`,
  colMethod: 'Method',
  colSqlInfo: 'SQL / Info',

  toastTargetConnected: (app: string) => `Connected to target app (${app}).`,
  toastTargetOffline: 'Saved target URL, but target app is currently offline.',
  toastCaptureStarted: (id: string) => `Capture (${id.slice(0, 15)}) started.`,
  toastCaptureStopped: 'Capture stopped and finalized in SQLite WAL.',
  toastDemoLoaded: 'Loaded Checkout Before/After demo captures.',
  toastSavedMeta: 'Updated capture label and tags.',
  toastReindexed: (leases: number) => `Reindexed capture (${leases} leases).`,
  toastDeleted: 'Capture deleted.',
  toastCopied: 'Copied to clipboard.',
};

export type Messages = typeof ko;

export function getCategoryLabel(cat: AttributionCategory, locale: Locale): string {
  if (locale === 'ko') {
    switch (cat) {
      case 'JDBC_EXECUTE':
        return 'JDBC 실행';
      case 'JDBC_COMMIT_ROLLBACK':
        return '커밋 / 롤백';
      case 'JDBC_OTHER':
        return '기타 JDBC';
      case 'EXTERNAL_IO_OBSERVED':
        return '외부 HTTP I/O';
      case 'NON_JDBC_RESIDUAL':
        return '비-JDBC 잔여';
      case 'UNKNOWN':
        return '미확인 (UNKNOWN)';
    }
  }
  switch (cat) {
    case 'JDBC_EXECUTE':
      return 'JDBC Execute';
    case 'JDBC_COMMIT_ROLLBACK':
      return 'Commit / Rollback';
    case 'JDBC_OTHER':
      return 'JDBC Other';
    case 'EXTERNAL_IO_OBSERVED':
      return 'External HTTP I/O';
    case 'NON_JDBC_RESIDUAL':
      return 'Non-JDBC Residual';
    case 'UNKNOWN':
      return 'Unknown';
  }
}

interface I18nContextValue {
  locale: Locale;
  setLocale: (next: Locale) => void;
  toggleLocale: () => void;
  t: Messages;
  catLabel: (cat: AttributionCategory) => string;
}

const I18nContext = createContext<I18nContextValue | null>(null);

export function I18nProvider({ children }: { children: ReactNode }) {
  const [locale, setLocaleState] = useState<Locale>(() => {
    try {
      const saved = window.localStorage.getItem(STORAGE_KEY);
      if (saved === 'en' || saved === 'ko') return saved;
    } catch {
      // ignore storage access errors
    }
    return 'ko';
  });

  const setLocale = useCallback((next: Locale) => {
    setLocaleState(next);
    try {
      window.localStorage.setItem(STORAGE_KEY, next);
    } catch {
      // ignore
    }
  }, []);

  const toggleLocale = useCallback(() => {
    setLocale(locale === 'ko' ? 'en' : 'ko');
  }, [locale, setLocale]);

  useEffect(() => {
    document.documentElement.lang = locale;
    document.title =
      locale === 'ko' ? 'Scree — JDBC 커넥션 풀 프로파일러' : 'Scree — JDBC Connection Pool Profiler';
  }, [locale]);

  const value = useMemo<I18nContextValue>(
    () => ({
      locale,
      setLocale,
      toggleLocale,
      t: (locale === 'ko' ? ko : en) as Messages,
      catLabel: (cat: AttributionCategory) => getCategoryLabel(cat, locale),
    }),
    [locale, setLocale, toggleLocale],
  );

  return <I18nContext.Provider value={value}>{children}</I18nContext.Provider>;
}

export function useI18n(): I18nContextValue {
  const ctx = useContext(I18nContext);
  if (!ctx) {
    throw new Error('useI18n must be used within I18nProvider');
  }
  return ctx;
}
