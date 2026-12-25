import type { FailedAcquire, LiveLeaseItem, PollGap, TimelineLane, TimelineLease } from '../types/scree';

export const DEFAULT_MAX_LEASES = 1500;
export const DEFAULT_MAX_FAILED = 300;
export const DEFAULT_MAX_GAPS = 200;

export interface RingBufferState {
  lastSeq: number | null;
  leases: LiveLeaseItem[];
  failedAcquires: FailedAcquire[];
  pollGaps: PollGap[];
  maxOffsetNanos: number;
}

export function createRingBufferState(): RingBufferState {
  return {
    lastSeq: null,
    leases: [],
    failedAcquires: [],
    pollGaps: [],
    maxOffsetNanos: 0,
  };
}

/** Checks whether incoming seq forms a gap that requires a RESYNC snapshot. */
export function checkSeqGap(lastSeq: number | null, incomingSeq: number): boolean {
  if (lastSeq === null) return false;
  return incomingSeq > lastSeq + 1;
}

export function applySnapshot(
  seq: number,
  recentLeases: LiveLeaseItem[],
  recentFailed: FailedAcquire[],
  pollGaps: PollGap[],
  maxLeases = DEFAULT_MAX_LEASES,
): RingBufferState {
  const deduped = dedupAndTrimLeases(recentLeases, maxLeases);
  const maxOffset = computeMaxOffset(deduped, recentFailed);
  return {
    lastSeq: seq,
    leases: deduped,
    failedAcquires: recentFailed.slice(-DEFAULT_MAX_FAILED),
    pollGaps: pollGaps.slice(-DEFAULT_MAX_GAPS),
    maxOffsetNanos: maxOffset,
  };
}

export function applyTick(
  state: RingBufferState,
  seq: number,
  windowToNanos: number,
  newLeases: LiveLeaseItem[],
  newFailed: FailedAcquire[],
  newGaps: PollGap[],
  maxLeases = DEFAULT_MAX_LEASES,
): { state: RingBufferState; needsResync: boolean } {
  if (state.lastSeq !== null && seq <= state.lastSeq) {
    return { state, needsResync: false };
  }
  const needsResync = checkSeqGap(state.lastSeq, seq);
  const leases = newLeases.length > 0 ? dedupAndTrimLeases([...state.leases, ...newLeases], maxLeases) : state.leases;
  const failedAcquires =
    newFailed.length > 0 ? [...state.failedAcquires, ...newFailed].slice(-DEFAULT_MAX_FAILED) : state.failedAcquires;
  const pollGaps = newGaps.length > 0 ? [...state.pollGaps, ...newGaps].slice(-DEFAULT_MAX_GAPS) : state.pollGaps;
  const maxOffsetNanos = Math.max(state.maxOffsetNanos, windowToNanos, computeMaxOffset(newLeases, newFailed));
  return {
    state: {
      lastSeq: seq,
      leases,
      failedAcquires,
      pollGaps,
      maxOffsetNanos,
    },
    needsResync,
  };
}

export function groupLeasesIntoLanes(leases: LiveLeaseItem[]): TimelineLane[] {
  const byConn = new Map<number, TimelineLease[]>();
  for (const item of leases) {
    let list = byConn.get(item.mysqlConnectionId);
    if (!list) {
      list = [];
      byConn.set(item.mysqlConnectionId, list);
    }
    list.push({
      leaseId: item.leaseId,
      acquireAttemptId: item.leaseId,
      acquireStartNanos: item.acquireStartNanos,
      startOffsetNanos: item.startOffsetNanos,
      endOffsetNanos: item.endOffsetNanos,
      route: item.route,
      requestId: null,
      transactionId: null,
      txEndOffsetNanos: item.txEndOffsetNanos,
      leaseStatus: 'CLOSED',
      osivExtended: item.osivExtended,
      hasLockWait: item.hasLockWait,
      slices: item.slices,
    });
  }
  const sortedConnIds = Array.from(byConn.keys()).sort((a, b) => a - b);
  return sortedConnIds.map((connId, idx) => ({
    slotIndex: idx,
    mysqlConnectionId: connId,
    leases: byConn.get(connId)!.sort((a, b) => a.startOffsetNanos - b.startOffsetNanos),
  }));
}

function dedupAndTrimLeases(items: LiveLeaseItem[], maxLeases: number): LiveLeaseItem[] {
  const map = new Map<number, LiveLeaseItem>();
  for (const item of items) {
    map.set(item.leaseId, item);
  }
  const arr = Array.from(map.values()).sort((a, b) => a.startOffsetNanos - b.startOffsetNanos);
  return arr.length > maxLeases ? arr.slice(arr.length - maxLeases) : arr;
}

function computeMaxOffset(leases: LiveLeaseItem[], failed: FailedAcquire[]): number {
  let max = 0;
  for (const l of leases) {
    if (l.endOffsetNanos > max) max = l.endOffsetNanos;
  }
  for (const f of failed) {
    if (f.endOffsetNanos > max) max = f.endOffsetNanos;
  }
  return max;
}
