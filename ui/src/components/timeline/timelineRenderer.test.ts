import { describe, expect, it } from 'vitest';
import type { CanvasPalette } from '../common/format';
import type { FailedAcquire, PollGap, TimelineLane } from '../../types/scree';
import {
  BAR_H,
  FAILED_LANE_H,
  findHitRect,
  LANE_H,
  LEFT_GUTTER,
  renderTimeline,
  TOP_AXIS,
} from './timelineRenderer';

const TEST_PALETTE: CanvasPalette = {
  bgCanvas: '#0f1419',
  bgGutter: '#151b22',
  gridColor: '#24303c',
  textPrimary: '#e6edf3',
  textMuted: '#8b949e',
  accentPrimary: '#3fb950',
  accentPrimaryDim: 'rgba(63,185,80,0.2)',
  catWait: '#d29922',
  catJdbcExec: '#58a6ff',
  catJdbcTx: '#a371f7',
  catJdbcOther: '#6e7681',
  catExtIo: '#60a5fa',
  catResidual: '#f0883e',
  catUnknown: '#8b949e',
  catLock: '#f85149',
  catError: '#da3633',
  hatchBg: '#1c242d',
  hatchStroke: '#485666',
};

interface MockCanvasSpy {
  ctx: CanvasRenderingContext2D;
  fillRects: Array<{ fillStyle: unknown; x: number; y: number; w: number; h: number }>;
  strokeRects: Array<{ strokeStyle: unknown; x: number; y: number; w: number; h: number }>;
  texts: string[];
  lineDashCalls: number[][];
}

function createMockContext(): MockCanvasSpy {
  const fillRects: MockCanvasSpy['fillRects'] = [];
  const strokeRects: MockCanvasSpy['strokeRects'] = [];
  const texts: string[] = [];
  const lineDashCalls: number[][] = [];

  const ctxObj = {
    fillStyle: '' as unknown,
    strokeStyle: '' as unknown,
    lineWidth: 1,
    font: '',
    textBaseline: 'alphabetic' as CanvasTextBaseline,
    textAlign: 'left' as CanvasTextAlign,
    fillRect(x: number, y: number, w: number, h: number) {
      fillRects.push({ fillStyle: this.fillStyle, x, y, w, h });
    },
    strokeRect(x: number, y: number, w: number, h: number) {
      strokeRects.push({ strokeStyle: this.strokeStyle, x, y, w, h });
    },
    fillText(text: string) {
      texts.push(text);
    },
    setLineDash(segments: number[]) {
      lineDashCalls.push([...segments]);
    },
    beginPath() {},
    moveTo() {},
    lineTo() {},
    closePath() {},
    stroke() {},
    fill() {},
    save() {},
    restore() {},
  };

  return {
    ctx: ctxObj as unknown as CanvasRenderingContext2D,
    fillRects,
    strokeRects,
    texts,
    lineDashCalls,
  };
}

describe('timelineRenderer', () => {
  const MS = 1_000_000;

  it('culls out-of-viewport leases, clamps partial bars, and renders OSIV/lock/gap overlays', () => {
    const spy = createMockContext();
    const lanes: TimelineLane[] = [
      {
        slotIndex: 0,
        mysqlConnectionId: 42,
        leases: [
          // Completely before viewport [100ms, 200ms] -> must be culled
          {
            leaseId: 1,
            acquireAttemptId: 1,
            acquireStartNanos: 10 * MS,
            startOffsetNanos: 12 * MS,
            endOffsetNanos: 50 * MS,
            route: 'GET /old',
            requestId: 1,
            transactionId: 1,
            txEndOffsetNanos: 48 * MS,
            leaseStatus: 'CLOSED',
            osivExtended: false,
            postTxIdleHold: false,
            hasLockWait: false,
            slices: [{ category: 'JDBC_EXECUTE', startOffsetNanos: 12 * MS, endOffsetNanos: 50 * MS }],
          },
          // Partially overlaps left edge & extends with OSIV + lock wait
          {
            leaseId: 2,
            acquireAttemptId: 2,
            acquireStartNanos: 80 * MS,
            startOffsetNanos: 90 * MS,
            endOffsetNanos: 160 * MS,
            route: 'POST /orders',
            requestId: 2,
            transactionId: 2,
            txEndOffsetNanos: 120 * MS,
            leaseStatus: 'CLOSED',
            osivExtended: true,
            postTxIdleHold: false,
            hasLockWait: true,
            slices: [
              { category: 'JDBC_EXECUTE', startOffsetNanos: 90 * MS, endOffsetNanos: 120 * MS },
              { category: 'UNKNOWN', startOffsetNanos: 120 * MS, endOffsetNanos: 160 * MS },
            ],
          },
          // Ultra-short lease inside viewport
          {
            leaseId: 3,
            acquireAttemptId: 3,
            acquireStartNanos: 180 * MS,
            startOffsetNanos: 180 * MS,
            endOffsetNanos: 180 * MS + 10_000,
            route: 'GET /ping',
            requestId: 3,
            transactionId: null,
            txEndOffsetNanos: null,
            leaseStatus: 'CLOSED',
            osivExtended: false,
            postTxIdleHold: false,
            hasLockWait: false,
            slices: [],
          },
        ],
      },
    ];
    const failedAcquires: FailedAcquire[] = [
      {
        acquireAttemptId: 99,
        requestId: 9,
        route: 'POST /checkout',
        startOffsetNanos: 130 * MS,
        endOffsetNanos: 150 * MS,
        errorClass: 'SQLTransientConnectionException',
      },
    ];
    const pollGaps: PollGap[] = [{ fromNanos: 110 * MS, toNanos: 125 * MS }];
    const fakeHatch = { kind: 'hatch' } as unknown as CanvasPattern;

    const hits = renderTimeline({
      ctx: spy.ctx,
      width: 616,
      height: 200,
      lanes,
      failedAcquires,
      pollGaps,
      fromNanos: 100 * MS,
      toNanos: 200 * MS,
      showPollGaps: true,
      selectedLeaseId: 2,
      dragState: { mode: 'brush', startX: 150, curX: 350 },
      palette: TEST_PALETTE,
      hatchPattern: fakeHatch,
    });

    // Lease #1 culled; Leases #2 and #3 remain
    expect(hits.map((h) => h.lease.leaseId)).toEqual([2, 3]);
    // Lease #2 clamped to LEFT_GUTTER
    expect(hits[0].x).toBe(LEFT_GUTTER);
    expect(hits[0].y).toBe(TOP_AXIS + FAILED_LANE_H + (LANE_H - BAR_H) / 2);
    // Lease #3 has minimum visual width of 2px
    expect(hits[1].w).toBeGreaterThanOrEqual(2);

    // Selected border + brush overlay strokeRect drawn
    expect(spy.strokeRects.some((r) => r.strokeStyle === TEST_PALETTE.textPrimary)).toBe(true);
    expect(spy.strokeRects.some((r) => r.strokeStyle === TEST_PALETTE.accentPrimary)).toBe(true);
    // OSIV dashed vertical line drawn
    expect(spy.lineDashCalls.some((d) => d.length === 2 && d[0] === 3 && d[1] === 2)).toBe(true);
    // Hatch pattern applied for poll gap and UNKNOWN slice
    expect(spy.fillRects.filter((r) => r.fillStyle === fakeHatch).length).toBeGreaterThanOrEqual(2);
    // Gutter lane label rendered
    expect(spy.texts).toContain('Conn #42');
    expect(spy.texts).toContain('Failed Acq');
  });

  it('finds hit rects with 6px minimum width, vertical tolerance, and topmost precedence', () => {
    const baseLease = {
      leaseId: 10,
      acquireAttemptId: 10,
      acquireStartNanos: 0,
      startOffsetNanos: 0,
      endOffsetNanos: 100,
      route: null,
      requestId: null,
      transactionId: null,
      txEndOffsetNanos: null,
      leaseStatus: 'CLOSED',
      osivExtended: false,
      postTxIdleHold: false,
      hasLockWait: false,
      slices: [],
    };
    const hits = [
      { lease: baseLease, connId: 1, x: 200, y: 60, w: 2, h: 20 },
      { lease: { ...baseLease, leaseId: 11 }, connId: 1, x: 200, y: 60, w: 2, h: 20 },
    ];

    // Within 6px minimum width & ±4px vertical tolerance -> returns topmost (lease 11)
    const hit = findHitRect(hits, 205, 57);
    expect(hit?.lease.leaseId).toBe(11);
    expect(hit?.mx).toBe(205);
    expect(hit?.my).toBe(57);

    // Outside tolerance -> null
    expect(findHitRect(hits, 210, 65)).toBeNull();
    expect(findHitRect(hits, 202, 50)).toBeNull();
  });
});
