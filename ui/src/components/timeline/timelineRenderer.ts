import type { FailedAcquire, PollGap, TimelineLane, TimelineLease } from '../../types/scree';
import { categoryCanvasColor, formatAxisTime, type CanvasPalette } from '../common/format';
import { matchesLeaseQuery } from './timelineShortcuts';

export const LEFT_GUTTER = 104;
export const TOP_AXIS = 28;
export const FAILED_LANE_H = 26;
export const LANE_H = 34;
export const BAR_H = 20;

export interface HitRect {
  lease: TimelineLease;
  connId: number;
  x: number;
  y: number;
  w: number;
  h: number;
}

export interface TimelineDragOverlay {
  mode: 'pan' | 'brush';
  startX: number;
  curX: number;
}

export interface RenderTimelineParams {
  ctx: CanvasRenderingContext2D;
  width: number;
  height: number;
  lanes: TimelineLane[];
  failedAcquires: FailedAcquire[];
  pollGaps: PollGap[];
  fromNanos: number;
  toNanos: number;
  showPollGaps: boolean;
  selectedLeaseId?: number | null;
  highlightQuery?: string;
  dragState: TimelineDragOverlay | null;
  palette: CanvasPalette;
  hatchPattern: CanvasPattern | null;
}

export function createHatchPattern(
  ctx: CanvasRenderingContext2D,
  palette: CanvasPalette,
): CanvasPattern | null {
  const patCanvas = document.createElement('canvas');
  patCanvas.width = 8;
  patCanvas.height = 8;
  const pctx = patCanvas.getContext('2d');
  if (!pctx) return null;
  pctx.fillStyle = palette.hatchBg;
  pctx.fillRect(0, 0, 8, 8);
  pctx.strokeStyle = palette.hatchStroke;
  pctx.lineWidth = 1.2;
  pctx.beginPath();
  pctx.moveTo(0, 8);
  pctx.lineTo(8, 0);
  pctx.stroke();
  return ctx.createPattern(patCanvas, 'repeat');
}

export function renderTimeline(params: RenderTimelineParams): HitRect[] {
  const {
    ctx,
    width: w,
    height: h,
    lanes,
    failedAcquires,
    pollGaps,
    fromNanos,
    toNanos,
    showPollGaps,
    selectedLeaseId,
    highlightQuery,
    dragState,
    palette,
    hatchPattern,
  } = params;
  const activeQuery = (highlightQuery ?? '').trim();

  ctx.fillStyle = palette.bgCanvas;
  ctx.fillRect(0, 0, w, h);

  const plotW = Math.max(1, w - LEFT_GUTTER - 12);
  const plotRight = LEFT_GUTTER + plotW;
  const span = Math.max(1, toNanos - fromNanos);
  const toX = (ns: number) => LEFT_GUTTER + ((ns - fromNanos) / span) * plotW;
  const clampX = (x: number) => Math.min(plotRight, Math.max(LEFT_GUTTER, x));

  // Time axis gridlines & ticks
  const tickCount = Math.max(4, Math.min(10, Math.floor(plotW / 110)));
  ctx.font = '11px "JetBrains Mono", ui-monospace, monospace';
  ctx.textBaseline = 'middle';
  for (let i = 0; i <= tickCount; i++) {
    const t = fromNanos + (span * i) / tickCount;
    const x = Math.round(toX(t)) + 0.5;
    ctx.strokeStyle = palette.gridColor;
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.moveTo(x, TOP_AXIS);
    ctx.lineTo(x, h);
    ctx.stroke();
    ctx.fillStyle = palette.textMuted;
    ctx.textAlign = i === tickCount ? 'right' : i === 0 ? 'left' : 'center';
    ctx.fillText(formatAxisTime(t), i === 0 ? x + 4 : x, TOP_AXIS / 2);
  }

  // Poll gap vertical bands
  if (showPollGaps) {
    for (const gap of pollGaps) {
      if (gap.toNanos < fromNanos || gap.fromNanos > toNanos) continue;
      const x1 = clampX(toX(gap.fromNanos));
      const x2 = clampX(toX(gap.toNanos));
      ctx.fillStyle = hatchPattern ?? palette.hatchBg;
      ctx.fillRect(x1, TOP_AXIS, Math.max(2, x2 - x1), h - TOP_AXIS);
    }
  }

  // Failed acquires lane separator
  const failedY = TOP_AXIS;
  ctx.strokeStyle = palette.gridColor;
  ctx.beginPath();
  ctx.moveTo(0, failedY + FAILED_LANE_H + 0.5);
  ctx.lineTo(w, failedY + FAILED_LANE_H + 0.5);
  ctx.stroke();

  // Failed acquire markers clamped to plot bounds
  for (const f of failedAcquires) {
    if (f.endOffsetNanos < fromNanos || f.startOffsetNanos > toNanos) continue;
    const rawFx = toX(f.startOffsetNanos);
    const rawFxEnd = toX(f.endOffsetNanos);
    const fx = clampX(rawFx);
    const fxEnd = clampX(rawFxEnd);
    const cy = failedY + FAILED_LANE_H / 2;
    ctx.strokeStyle = palette.catError;
    ctx.lineWidth = 2;
    if (fxEnd > fx) {
      ctx.beginPath();
      ctx.moveTo(fx, cy);
      ctx.lineTo(fxEnd, cy);
      ctx.stroke();
    }
    if (rawFxEnd >= LEFT_GUTTER && rawFxEnd <= plotRight) {
      ctx.beginPath();
      ctx.moveTo(fxEnd - 4, cy - 4);
      ctx.lineTo(fxEnd + 4, cy + 4);
      ctx.moveTo(fxEnd + 4, cy - 4);
      ctx.lineTo(fxEnd - 4, cy + 4);
      ctx.stroke();
    }
  }

  // Physical session lanes
  const rects: HitRect[] = [];
  lanes.forEach((lane, idx) => {
    const yTop = TOP_AXIS + FAILED_LANE_H + idx * LANE_H;
    const barY = yTop + (LANE_H - BAR_H) / 2;

    ctx.strokeStyle = palette.gridColor;
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.moveTo(0, yTop + LANE_H + 0.5);
    ctx.lineTo(w, yTop + LANE_H + 0.5);
    ctx.stroke();

    for (const lease of lane.leases) {
      if (lease.endOffsetNanos < fromNanos || lease.acquireStartNanos > toNanos) continue;

      // Yellow Acquire Wait lead line (clamped to [LEFT_GUTTER, plotRight])
      if (lease.acquireStartNanos < lease.startOffsetNanos) {
        const wx1 = clampX(toX(lease.acquireStartNanos));
        const wx2 = clampX(toX(lease.startOffsetNanos));
        if (wx2 > wx1) {
          ctx.strokeStyle = palette.catWait;
          ctx.lineWidth = 2.5;
          ctx.beginPath();
          ctx.moveTo(wx1, barY + BAR_H / 2);
          ctx.lineTo(wx2, barY + BAR_H / 2);
          ctx.stroke();
        }
      }

      // Only draw lease body & register hit rect when lease body intersects viewport
      if (lease.endOffsetNanos < fromNanos || lease.startOffsetNanos > toNanos) {
        continue;
      }

      const bx1 = clampX(toX(lease.startOffsetNanos));
      const bx2 = clampX(toX(lease.endOffsetNanos));
      const bw = Math.max(2, bx2 - bx1);
      const isMatch = !activeQuery || matchesLeaseQuery(lease, activeQuery);

      ctx.save();
      if (!isMatch) {
        ctx.globalAlpha = 0.22;
      }

      if (lease.slices.length > 0) {
        for (const s of lease.slices) {
          if (s.endOffsetNanos < fromNanos || s.startOffsetNanos > toNanos) continue;
          const sx1 = clampX(toX(s.startOffsetNanos));
          const sx2 = clampX(toX(s.endOffsetNanos));
          const sw = Math.max(1, sx2 - sx1);
          if (s.category === 'UNKNOWN' && hatchPattern) {
            ctx.fillStyle = hatchPattern;
          } else {
            ctx.fillStyle = categoryCanvasColor(s.category, palette);
          }
          ctx.fillRect(sx1, barY, sw, BAR_H);
        }
      } else {
        ctx.fillStyle = palette.catJdbcExec;
        ctx.fillRect(bx1, barY, bw, BAR_H);
      }

      if (selectedLeaseId === lease.leaseId || (activeQuery && isMatch)) {
        ctx.strokeStyle = palette.textPrimary;
        ctx.lineWidth = selectedLeaseId === lease.leaseId ? 2 : 1.2;
        ctx.strokeRect(bx1 - 1, barY - 1, bw + 2, BAR_H + 2);
      }
      ctx.restore();

      if (lease.osivExtended && lease.txEndOffsetNanos !== null) {
        const txX = toX(lease.txEndOffsetNanos);
        if (txX >= LEFT_GUTTER && txX <= plotRight) {
          ctx.save();
          ctx.strokeStyle = palette.catJdbcTx;
          ctx.lineWidth = 1.5;
          ctx.setLineDash([3, 2]);
          ctx.beginPath();
          ctx.moveTo(txX, barY - 3);
          ctx.lineTo(txX, barY + BAR_H + 3);
          ctx.stroke();
          ctx.restore();
        }
      }

      if (lease.hasLockWait) {
        const mx = bx1 + bw / 2;
        ctx.fillStyle = palette.catLock;
        ctx.beginPath();
        ctx.moveTo(mx, barY - 6);
        ctx.lineTo(mx - 4, barY - 1);
        ctx.lineTo(mx + 4, barY - 1);
        ctx.closePath();
        ctx.fill();
      }

      rects.push({ lease, connId: lane.mysqlConnectionId, x: bx1, y: barY, w: bw, h: BAR_H });
    }
  });

  // Left gutter drawn on top so panned bars clip cleanly
  ctx.fillStyle = palette.bgGutter;
  ctx.fillRect(0, 0, LEFT_GUTTER, h);
  ctx.strokeStyle = palette.gridColor;
  ctx.lineWidth = 1;
  ctx.beginPath();
  ctx.moveTo(LEFT_GUTTER + 0.5, 0);
  ctx.lineTo(LEFT_GUTTER + 0.5, h);
  ctx.stroke();

  ctx.fillStyle = palette.textMuted;
  ctx.textAlign = 'left';
  ctx.fillText('Failed Acq', 10, TOP_AXIS + FAILED_LANE_H / 2);

  lanes.forEach((lane, idx) => {
    const yTop = TOP_AXIS + FAILED_LANE_H + idx * LANE_H;
    ctx.fillStyle = palette.textPrimary;
    ctx.fillText(
      lane.mysqlConnectionId >= 0 ? `Conn #${lane.mysqlConnectionId}` : `Slot ${lane.slotIndex}`,
      10,
      yTop + LANE_H / 2,
    );
  });

  // Top axis bottom border
  ctx.strokeStyle = palette.gridColor;
  ctx.beginPath();
  ctx.moveTo(0, TOP_AXIS + 0.5);
  ctx.lineTo(w, TOP_AXIS + 0.5);
  ctx.stroke();

  // Brush selection overlay
  if (dragState?.mode === 'brush') {
    const x1 = clampX(Math.min(dragState.startX, dragState.curX));
    const x2 = clampX(Math.max(dragState.startX, dragState.curX));
    ctx.fillStyle = palette.accentPrimaryDim;
    ctx.fillRect(x1, TOP_AXIS, x2 - x1, h - TOP_AXIS);
    ctx.strokeStyle = palette.accentPrimary;
    ctx.lineWidth = 1;
    ctx.strokeRect(x1, TOP_AXIS, x2 - x1, h - TOP_AXIS);
  }

  return rects;
}

export function findHitRect(
  hits: HitRect[],
  x: number,
  y: number,
): (HitRect & { mx: number; my: number }) | null {
  for (let i = hits.length - 1; i >= 0; i--) {
    const h = hits[i];
    if (x >= h.x && x <= h.x + Math.max(h.w, 6) && y >= h.y - 4 && y <= h.y + h.h + 4) {
      return { ...h, mx: x, my: y };
    }
  }
  return null;
}
