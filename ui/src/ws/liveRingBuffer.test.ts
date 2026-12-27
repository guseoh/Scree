import { describe, expect, it } from 'vitest';
import type { LiveLeaseItem } from '../types/scree';
import {
  applySnapshot,
  applyTick,
  checkSeqGap,
  createRingBufferState,
  groupLeasesIntoLanes,
} from './liveRingBuffer';

function makeLease(leaseId: number, connId: number, startMs: number, endMs: number): LiveLeaseItem {
  return {
    leaseId,
    mysqlConnectionId: connId,
    acquireStartNanos: (startMs - 1) * 1_000_000,
    startOffsetNanos: startMs * 1_000_000,
    endOffsetNanos: endMs * 1_000_000,
    route: 'GET /api/orders',
    hasLockWait: false,
    osivExtended: false,
    postTxIdleHold: false,
    txEndOffsetNanos: null,
    slices: [
      {
        category: 'JDBC_EXECUTE',
        startOffsetNanos: startMs * 1_000_000,
        endOffsetNanos: endMs * 1_000_000,
      },
    ],
  };
}

describe('liveRingBuffer', () => {
  it('detects sequence gaps that require RESYNC', () => {
    expect(checkSeqGap(null, 5)).toBe(false);
    expect(checkSeqGap(5, 6)).toBe(false);
    expect(checkSeqGap(5, 8)).toBe(true);
  });

  it('deduplicates leases, enforces max cap, and ignores stale seq ticks', () => {
    let state = applySnapshot(10, [makeLease(1, 42, 10, 20), makeLease(2, 38, 12, 25)], [], [], 3);
    expect(state.leases).toHaveLength(2);

    // Stale tick must be ignored
    const stale = applyTick(state, 9, 30_000_000, [makeLease(99, 42, 1, 2)], [], [], 3);
    expect(stale.needsResync).toBe(false);
    expect(stale.state.leases).toHaveLength(2);

    // Normal sequential tick appending duplicate + new leases trims to cap=3
    const next = applyTick(
      state,
      11,
      50_000_000,
      [makeLease(2, 38, 12, 26), makeLease(3, 42, 30, 40), makeLease(4, 42, 42, 50)],
      [],
      [],
      3,
    );
    expect(next.needsResync).toBe(false);
    expect(next.state.leases.map((l) => l.leaseId)).toEqual([2, 3, 4]);

    // Gap tick flags needsResync
    const gap = applyTick(next.state, 15, 60_000_000, [], [], [], 3);
    expect(gap.needsResync).toBe(true);
    expect(gap.state.lastSeq).toBe(15);
  });

  it('groups leases by physical MySQL connection ID sorted ascending', () => {
    const empty = createRingBufferState();
    expect(groupLeasesIntoLanes(empty.leases)).toEqual([]);

    const lanes = groupLeasesIntoLanes([
      makeLease(10, 99, 20, 30),
      makeLease(11, 42, 10, 15),
      makeLease(12, 99, 5, 12),
    ]);
    expect(lanes.map((l) => l.mysqlConnectionId)).toEqual([42, 99]);
    expect(lanes[1].leases.map((l) => l.leaseId)).toEqual([12, 10]);
  });

  it('deduplicates failedAcquires by acquireAttemptId and pollGaps by range key', () => {
    const f1 = {
      acquireAttemptId: 101,
      requestId: 1,
      route: 'GET /a',
      startOffsetNanos: 1_000_000,
      endOffsetNanos: 5_000_000,
      errorClass: 'SQLTransientConnectionException',
    };
    const f1Dup = { ...f1, endOffsetNanos: 6_000_000 };
    const f2 = { ...f1, acquireAttemptId: 102, startOffsetNanos: 8_000_000, endOffsetNanos: 9_000_000 };
    const g1 = { fromNanos: 10_000_000, toNanos: 20_000_000 };
    const g2 = { fromNanos: 30_000_000, toNanos: 40_000_000 };

    const snap = applySnapshot(1, [], [f1, f1Dup], [g1, g1]);
    expect(snap.failedAcquires).toHaveLength(1);
    expect(snap.failedAcquires[0].endOffsetNanos).toBe(6_000_000);
    expect(snap.pollGaps).toHaveLength(1);

    const tick = applyTick(snap, 2, 50_000_000, [], [f1Dup, f2], [g1, g2]);
    expect(tick.state.failedAcquires.map((f) => f.acquireAttemptId)).toEqual([101, 102]);
    expect(tick.state.pollGaps).toEqual([g1, g2]);
    expect(tick.state.maxOffsetNanos).toBe(50_000_000);
  });

  it('maintains monotonic maxOffsetNanos across empty ticks and handles unknown connId (-1)', () => {
    const snap = applySnapshot(1, [makeLease(1, -1, 10, 25)], [], []);
    expect(snap.maxOffsetNanos).toBe(25_000_000);

    const tick = applyTick(snap, 2, 10_000_000, [], [], []);
    expect(tick.state.maxOffsetNanos).toBe(25_000_000);

    const lanes = groupLeasesIntoLanes(tick.state.leases);
    expect(lanes).toHaveLength(1);
    expect(lanes[0].mysqlConnectionId).toBe(-1);
    expect(lanes[0].slotIndex).toBe(0);
  });
});
