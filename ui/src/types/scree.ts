export type AttributionCategory =
  | 'JDBC_EXECUTE'
  | 'JDBC_COMMIT_ROLLBACK'
  | 'JDBC_OTHER'
  | 'EXTERNAL_IO_OBSERVED'
  | 'NON_JDBC_RESIDUAL'
  | 'UNKNOWN';

export interface PercentileStats {
  p50: number;
  p95: number;
  p99: number;
  max: number;
}

export interface TargetStatusResponse {
  connected: boolean;
  controlBaseUrl: string;
  status?: {
    state: string;
    appName: string | null;
    poolName: string | null;
    maxPoolSize: number | null;
    activeConnections: number | null;
    pendingThreads: number | null;
    currentCapture: {
      captureId: string;
      label: string;
      startedAtUtc: string;
      elapsedMs: number;
      durationLimitSec: number | null;
      observedEvents: number;
      droppedEvents: number;
      openLeases: number;
    } | null;
  };
  error?: string;
}

export interface CaptureSummary {
  captureId: string;
  label: string;
  tags: string[];
  schemaVersion: number;
  utcAnchor: string;
  durationNanos: number;
  status: string;
  completeness: string;
  observedEvents: number;
  writtenEvents: number;
  droppedEvents: number;
  openLeases: number;
  sqlFingerprintMode: string;
  poolName: string | null;
  maxPoolSize: number | null;
  eventsPath: string;
  createdAt: string;
  updatedAt: string;
}

export interface AttributionBreakdown {
  category: AttributionCategory;
  totalNanos: number;
  ratio: number;
}

export interface RouteSummary {
  httpMethod: string;
  route: string;
  requestCount: number;
  avgLeasesPerRequest: number;
  p95AcquireWaitMs: number;
  p95LeaseDurationMs: number;
  avgSqlPerLease: number;
  avgSqlPerRequest: number;
}

export interface CaptureOverview {
  captureId: string;
  label: string;
  status: string;
  completeness: string;
  warnings: string[];
  pool: {
    poolName: string | null;
    maxPoolSize: number | null;
    peakActiveLeases: number;
    observedPhysicalSessions: number;
  };
  kpis: {
    totalRequests: number;
    totalAcquireAttempts: number;
    failedAcquireAttempts: number;
    totalLeases: number;
    openLeasesAtEnd: number;
    acquireWaitMs: PercentileStats;
    leaseDurationMs: PercentileStats;
    lockWaitObservations: number;
    nPlusOneSuspectedLeases: number;
    osivExtendedLeases: number;
    nPlusOneSuspectedRequests: number;
    postTxIdleHoldLeases: number;
    repeatedAcquireRequests: number;
    concurrentLeaseRequests: number;
    externalIoInTxCalls: number;
  };
  attributionBreakdown: AttributionBreakdown[];
  topRoutes: RouteSummary[];
  connectionWarnings: ConnectionWarning[];
}

export type ConnectionWarningType = 'CONCURRENT_LEASES' | 'EXTERNAL_IO_IN_TX' | 'REPEATED_ACQUIRE';

export interface ConnectionWarning {
  type: ConnectionWarningType;
  route: string | null;
  requestCount: number;
  maxPerRequest: number;
  sampleLeaseId: number | null;
  target: string | null;
  callCount: number;
  totalCallMs: number;
}

export type PoolWaits = {
  name: string | null;
  capacity: number | null;
  peak: number;
  failures: number;
  p95Ms: number;
  waits: {
    attemptId: number;
    requestId: number | null;
    route: string | null;
    failed: boolean;
    ms: number;
    holders: { leaseId: number; route: string | null; sameRequest: boolean; overlapMs: number }[];
  }[];
}[];

export interface TimelineSlice {
  category: AttributionCategory;
  startOffsetNanos: number;
  endOffsetNanos: number;
}

export interface TimelineLease {
  leaseId: number;
  acquireAttemptId: number;
  acquireStartNanos: number;
  startOffsetNanos: number;
  endOffsetNanos: number;
  route: string | null;
  poolName?: string | null;
  requestId: number | null;
  transactionId: number | null;
  txEndOffsetNanos: number | null;
  leaseStatus: string;
  osivExtended: boolean;
  postTxIdleHold: boolean;
  hasLockWait: boolean;
  slices: TimelineSlice[];
}

export interface TimelineLane {
  slotIndex: number;
  mysqlConnectionId: number;
  leases: TimelineLease[];
}

export interface FailedAcquire {
  acquireAttemptId: number;
  requestId: number | null;
  route: string | null;
  startOffsetNanos: number;
  endOffsetNanos: number;
  errorClass: string | null;
}

export interface PollGap {
  fromNanos: number;
  toNanos: number;
}

export interface TimelineResponse {
  captureDurationNanos: number;
  window: { fromNanos: number; toNanos: number };
  truncated: boolean;
  availablePools?: string[];
  lanes: TimelineLane[];
  failedAcquires: FailedAcquire[];
  pollGaps: PollGap[];
}

export interface LeaseTimeSliceRecord {
  leaseId: number;
  sliceOrder: number;
  attribution: AttributionCategory;
  sourceEventId: number | null;
  startOffsetNanos: number;
  endOffsetNanos: number;
  durationNanos: number;
}

export interface JdbcOperationRecord {
  eventId: number;
  leaseId: number;
  requestId: number | null;
  transactionId: number | null;
  sqlFingerprint: string | null;
  sqlTemplate: string | null;
  sqlKind: string | null;
  category: string;
  jdbcMethod: string;
  rollbackScope: string | null;
  outcome: string;
  errorClass: string | null;
  sqlState: string | null;
  vendorCode: number | null;
  startOffsetNanos: number;
  endOffsetNanos: number;
  durationNanos: number;
}

export interface LockWaitEdgeRecord {
  edgeId: number;
  pollId: number;
  waiterConnId: number;
  blockerConnId: number;
  waiterThreadId: number | null;
  blockerThreadId: number | null;
  waiterTrxId: string | null;
  blockerTrxId: string | null;
  waiterLeaseId: number | null;
  blockerLeaseId: number | null;
  waiterMappingStatus: string;
  blockerMappingStatus: string;
  lockSchema: string | null;
  lockTable: string | null;
  lockIndex: string | null;
  lockType: string | null;
  lockMode: string | null;
  lockStatus: string | null;
}

export interface LeaseDetailResponse {
  leaseId: number;
  acquireAttemptId: number;
  mysqlConnectionId: number | null;
  mysqlSessionStatus: string;
  acquiredRequestId: number | null;
  acquiredTransactionId: number | null;
  transaction: {
    transactionId: number;
    managerType: string;
    outcome: string;
    ambiguous: boolean;
    startOffsetNanos: number;
    endOffsetNanos: number;
    durationNanos: number;
  } | null;
  routeTemplate: string | null;
  leaseStatus: string;
  hasOverlappingEvents: boolean;
  osivExtended: boolean;
  postTxIdleHold: boolean;
  hasLockWait: boolean;
  acquireWaitNanos: number;
  startOffsetNanos: number;
  endOffsetNanos: number;
  durationNanos: number;
  callSite: string | null;
  slicesSumNanos: number;
  slicesExactMatch: boolean;
  slices: LeaseTimeSliceRecord[];
  operations: JdbcOperationRecord[];
  lockWaitEdges: LockWaitEdgeRecord[];
}

export interface LockNode {
  nodeId: string;
  kind: 'LEASE' | 'AMBIGUOUS_SESSION' | 'EXTERNAL_SESSION' | string;
  leaseId: number | null;
  mysqlConnectionId: number;
  route: string | null;
}

export interface LockEdgeAggregate {
  waiterNodeId: string;
  blockerNodeId: string;
  waiterMappingStatus: string;
  blockerMappingStatus: string;
  lockTable: string | null;
  lockIndex: string | null;
  lockType: string | null;
  lockMode: string | null;
  observedSamples: number;
  firstObservedNanos: number;
  lastObservedNanos: number;
}

export interface LocksResponse {
  polling: {
    enabled: boolean;
    configuredIntervalMs: number | null;
    sampleCount: number;
    failedSampleCount: number;
    pollGaps: PollGap[];
  };
  nodes: LockNode[];
  edges: LockEdgeAggregate[];
  rootBlockerNodeIds?: string[];
  deadlockCycles?: string[][];
}

export interface SqlHotspot {
  sqlFingerprint: string;
  sqlKind: string;
  sqlTemplate: string | null;
  executionCount: number;
  totalDurationMs: number;
  avgDurationMs: number;
  p95DurationMs: number;
  maxPerLeaseRepeat: number;
  nPlusOneSuspectedLeases: number;
  maxPerRequestRepeat: number;
  nPlusOneSuspectedRequests: number;
  affectedRoutes: string[];
  sampleLeaseIds: number[];
}

export interface SqlHotspotsResponse {
  sqlFingerprintMode: string;
  hotspots: SqlHotspot[];
}

export interface MetricDelta {
  base: number;
  target: number;
  delta: number;
  deltaRatio: number | null;
}

export interface CountDelta {
  base: number;
  target: number;
  delta: number;
}

export type SqlDiffStatus =
  | 'IMPROVED'
  | 'REGRESSED'
  | 'REMOVED_IN_TARGET'
  | 'NEW_IN_TARGET'
  | 'UNCHANGED';

export interface CompareReport {
  base: { captureId: string; label: string; completeness: string };
  target: { captureId: string; label: string; completeness: string };
  kpiDiff: {
    p95AcquireWaitMs: MetricDelta;
    p95LeaseDurationMs: MetricDelta;
    failedAcquireAttempts: CountDelta;
    lockWaitObservations: CountDelta;
    totalLeases: CountDelta;
    nPlusOneSuspectedLeases: CountDelta;
    osivExtendedLeases: CountDelta;
    nPlusOneSuspectedRequests: CountDelta;
    postTxIdleHoldLeases: CountDelta;
    repeatedAcquireRequests: CountDelta;
    concurrentLeaseRequests: CountDelta;
    externalIoInTxCalls: CountDelta;
  };
  attributionDiff: Array<{
    category: AttributionCategory;
    baseRatio: number;
    targetRatio: number;
    baseTotalMs: number;
    targetTotalMs: number;
  }>;
  routeDiffs: Array<{
    routeKey: string;
    baseP95LeaseMs: number;
    targetP95LeaseMs: number;
    baseAvgSqlPerLease: number;
    targetAvgSqlPerLease: number;
    baseAvgSqlPerRequest: number;
    targetAvgSqlPerRequest: number;
  }>;
  sqlDiffs: Array<{
    sqlFingerprint: string;
    sqlTemplate: string | null;
    status: SqlDiffStatus;
    baseCount: number;
    targetCount: number;
    baseAvgMs: number | null;
    targetAvgMs: number | null;
    baseCallsPerRequest: number | null;
    targetCallsPerRequest: number | null;
    baseTotalMs: number;
    targetTotalMs: number;
  }>;
}

export interface LiveKpis {
  elapsedMs: number;
  activeLeases: number;
  maxPoolSize: number | null;
  observedEvents: number;
  droppedEvents: number;
  recentAcquireP95Ms: number;
  recentLeaseP95Ms: number;
  failedAcquiresDelta: number;
  lockWaitsDelta: number;
}

export interface LiveLeaseItem {
  leaseId: number;
  mysqlConnectionId: number;
  acquireStartNanos: number;
  startOffsetNanos: number;
  endOffsetNanos: number;
  route: string | null;
  hasLockWait: boolean;
  osivExtended: boolean;
  postTxIdleHold: boolean;
  txEndOffsetNanos: number | null;
  slices: TimelineSlice[];
}

export interface LiveSnapshotMessage {
  type: 'SNAPSHOT';
  captureId: string;
  seq: number;
  status: string;
  completeness: string;
  label: string;
  poolName: string | null;
  maxPoolSize: number | null;
  kpis: LiveKpis;
  recentLeases: LiveLeaseItem[];
  recentFailedAcquires: FailedAcquire[];
  pollGaps: PollGap[];
}

export interface LiveTickMessage {
  type: 'LIVE_TICK';
  captureId: string;
  seq: number;
  windowNanos: { from: number; to: number };
  kpis: LiveKpis;
  newLeases: LiveLeaseItem[];
  newFailedAcquires: FailedAcquire[];
  newLockEdges: Array<{
    pollId: number;
    waiterConnId: number;
    blockerConnId: number;
    lockTable: string | null;
    lockMode: string | null;
  }>;
  pollGaps: PollGap[];
}

export interface LiveAlertMessage {
  type: 'ALERT';
  captureId: string;
  seq: number;
  severity: 'INFO' | 'WARN' | 'ERROR' | string;
  code: string;
  message: string;
  atOffsetNanos: number;
}

export interface CaptureCompletedMessage {
  type: 'CAPTURE_COMPLETED' | 'CAPTURE_FAILED';
  captureId: string;
  seq: number;
  completeness: string;
  summary: {
    observedEvents: number;
    writtenEvents: number;
    droppedEvents: number;
    openLeases: number;
  };
}

export type LiveWsMessage =
  | LiveSnapshotMessage
  | LiveTickMessage
  | LiveAlertMessage
  | CaptureCompletedMessage;
