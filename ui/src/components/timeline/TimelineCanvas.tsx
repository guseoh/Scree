import { useEffect, useMemo, useRef, useState } from 'react';
import type { FailedAcquire, PollGap, TimelineLane, TimelineLease } from '../../types/scree';
import { categoryColor, formatAxisTime, formatNanosAsMs } from '../common/format';

const LEFT_GUTTER = 104;
const TOP_AXIS = 28;
const FAILED_LANE_H = 26;
const LANE_H = 34;
const BAR_H = 20;

interface HitRect {
  lease: TimelineLease;
  connId: number;
  x: number;
  y: number;
  w: number;
  h: number;
}

export function TimelineCanvas({
  lanes,
  failedAcquires,
  pollGaps,
  fromNanos,
  toNanos,
  showPollGaps = true,
  height = 360,
  selectedLeaseId,
  onSelectLease,
  onRangeChange,
}: {
  lanes: TimelineLane[];
  failedAcquires: FailedAcquire[];
  pollGaps: PollGap[];
  fromNanos: number;
  toNanos: number;
  showPollGaps?: boolean;
  height?: number;
  selectedLeaseId?: number | null;
  onSelectLease?: (leaseId: number) => void;
  onRangeChange?: (nextFrom: number, nextTo: number) => void;
}) {
  const containerRef = useRef<HTMLDivElement>(null);
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const hitRectsRef = useRef<HitRect[]>([]);
  const [size, setSize] = useState({ width: 900, height });
  const [hovered, setHovered] = useState<{
    lease: TimelineLease;
    connId: number;
    x: number;
    y: number;
  } | null>(null);
  const [dragState, setDragState] = useState<{
    mode: 'pan' | 'brush';
    startX: number;
    curX: number;
    initFrom: number;
    initTo: number;
  } | null>(null);

  const computedHeight = useMemo(
    () => Math.max(height, TOP_AXIS + FAILED_LANE_H + lanes.length * LANE_H + 16),
    [height, lanes.length],
  );

  useEffect(() => {
    const el = containerRef.current;
    if (!el) return;
    const obs = new ResizeObserver((entries) => {
      const rect = entries[0]?.contentRect;
      if (rect && rect.width > 0) {
        setSize({ width: Math.floor(rect.width), height: computedHeight });
      }
    });
    obs.observe(el);
    return () => obs.disconnect();
  }, [computedHeight]);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    const rafId = window.requestAnimationFrame(() => {
      const dpr = window.devicePixelRatio || 1;
      const w = size.width;
      const h = computedHeight;
      canvas.width = Math.max(1, Math.floor(w * dpr));
      canvas.height = Math.max(1, Math.floor(h * dpr));
      canvas.style.width = `${w}px`;
      canvas.style.height = `${h}px`;
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

      const isLight = document.documentElement.getAttribute('data-theme') === 'light';
      const bgCanvas = isLight ? '#F4F6F8' : '#0F1419';
      const bgGutter = isLight ? '#FFFFFF' : '#161D24';
      const gridColor = isLight ? '#D8E0E8' : '#26323D';
      const textMuted = isLight ? '#64748B' : '#8B9AA8';
      const textPrimary = isLight ? '#141C24' : '#E6EDF3';

      ctx.fillStyle = bgCanvas;
      ctx.fillRect(0, 0, w, h);

      const plotW = Math.max(1, w - LEFT_GUTTER - 12);
      const span = Math.max(1, toNanos - fromNanos);
      const toX = (ns: number) => LEFT_GUTTER + ((ns - fromNanos) / span) * plotW;

      // Diagonal hatch pattern for UNKNOWN & POLL_GAP
      const patCanvas = document.createElement('canvas');
      patCanvas.width = 8;
      patCanvas.height = 8;
      const pctx = patCanvas.getContext('2d');
      let hatchPattern: CanvasPattern | null = null;
      if (pctx) {
        pctx.fillStyle = 'rgba(71, 85, 105, 0.28)';
        pctx.fillRect(0, 0, 8, 8);
        pctx.strokeStyle = 'rgba(148, 163, 184, 0.45)';
        pctx.lineWidth = 1.2;
        pctx.beginPath();
        pctx.moveTo(0, 8);
        pctx.lineTo(8, 0);
        pctx.stroke();
        hatchPattern = ctx.createPattern(patCanvas, 'repeat');
      }

      // Time axis gridlines & ticks
      const tickCount = Math.max(4, Math.min(10, Math.floor(plotW / 110)));
      ctx.font = '11px "JetBrains Mono", ui-monospace, monospace';
      ctx.textBaseline = 'middle';
      for (let i = 0; i <= tickCount; i++) {
        const t = fromNanos + (span * i) / tickCount;
        const x = Math.round(toX(t)) + 0.5;
        ctx.strokeStyle = gridColor;
        ctx.lineWidth = 1;
        ctx.beginPath();
        ctx.moveTo(x, TOP_AXIS);
        ctx.lineTo(x, h);
        ctx.stroke();
        ctx.fillStyle = textMuted;
        ctx.textAlign = i === tickCount ? 'right' : i === 0 ? 'left' : 'center';
        ctx.fillText(formatAxisTime(t), x, TOP_AXIS / 2);
      }

      // Poll gap vertical bands
      if (showPollGaps) {
        for (const gap of pollGaps) {
          if (gap.toNanos < fromNanos || gap.fromNanos > toNanos) continue;
          const x1 = Math.max(LEFT_GUTTER, toX(gap.fromNanos));
          const x2 = Math.min(LEFT_GUTTER + plotW, toX(gap.toNanos));
          ctx.fillStyle = hatchPattern ?? 'rgba(71, 85, 105, 0.32)';
          ctx.fillRect(x1, TOP_AXIS, Math.max(2, x2 - x1), h - TOP_AXIS);
        }
      }

      // Failed acquires lane separator
      const failedY = TOP_AXIS;
      ctx.strokeStyle = gridColor;
      ctx.beginPath();
      ctx.moveTo(0, failedY + FAILED_LANE_H + 0.5);
      ctx.lineTo(w, failedY + FAILED_LANE_H + 0.5);
      ctx.stroke();

      // Failed acquire X markers
      for (const f of failedAcquires) {
        if (f.endOffsetNanos < fromNanos || f.startOffsetNanos > toNanos) continue;
        const fx = toX(f.startOffsetNanos);
        const fxEnd = toX(f.endOffsetNanos);
        const cy = failedY + FAILED_LANE_H / 2;
        ctx.strokeStyle = '#F87171';
        ctx.lineWidth = 2;
        ctx.beginPath();
        ctx.moveTo(fx, cy);
        ctx.lineTo(Math.max(fx + 2, fxEnd), cy);
        ctx.stroke();
        ctx.beginPath();
        ctx.moveTo(fxEnd - 4, cy - 4);
        ctx.lineTo(fxEnd + 4, cy + 4);
        ctx.moveTo(fxEnd + 4, cy - 4);
        ctx.lineTo(fxEnd - 4, cy + 4);
        ctx.stroke();
      }

      // Physical session lanes
      const rects: HitRect[] = [];
      lanes.forEach((lane, idx) => {
        const yTop = TOP_AXIS + FAILED_LANE_H + idx * LANE_H;
        const barY = yTop + (LANE_H - BAR_H) / 2;

        ctx.strokeStyle = gridColor;
        ctx.lineWidth = 1;
        ctx.beginPath();
        ctx.moveTo(0, yTop + LANE_H + 0.5);
        ctx.lineTo(w, yTop + LANE_H + 0.5);
        ctx.stroke();

        for (const lease of lane.leases) {
          if (lease.endOffsetNanos < fromNanos || lease.acquireStartNanos > toNanos) continue;

          // Yellow Acquire Wait lead line
          if (lease.acquireStartNanos < lease.startOffsetNanos) {
            const wx1 = Math.max(LEFT_GUTTER, toX(lease.acquireStartNanos));
            const wx2 = Math.max(LEFT_GUTTER, toX(lease.startOffsetNanos));
            if (wx2 > wx1) {
              ctx.strokeStyle = '#FACC15';
              ctx.lineWidth = 2.5;
              ctx.beginPath();
              ctx.moveTo(wx1, barY + BAR_H / 2);
              ctx.lineTo(wx2, barY + BAR_H / 2);
              ctx.stroke();
            }
          }

          const bx1 = Math.max(LEFT_GUTTER, toX(lease.startOffsetNanos));
          const bx2 = Math.min(LEFT_GUTTER + plotW, toX(lease.endOffsetNanos));
          const bw = Math.max(2, bx2 - bx1);

          // Exclusive slices
          if (lease.slices.length > 0) {
            for (const s of lease.slices) {
              if (s.endOffsetNanos < fromNanos || s.startOffsetNanos > toNanos) continue;
              const sx1 = Math.max(LEFT_GUTTER, toX(s.startOffsetNanos));
              const sx2 = Math.min(LEFT_GUTTER + plotW, toX(s.endOffsetNanos));
              const sw = Math.max(1, sx2 - sx1);
              if (s.category === 'UNKNOWN' && hatchPattern) {
                ctx.fillStyle = hatchPattern;
              } else {
                ctx.fillStyle = categoryColor(s.category);
              }
              ctx.fillRect(sx1, barY, sw, BAR_H);
            }
          } else {
            ctx.fillStyle = '#2DD4BF';
            ctx.fillRect(bx1, barY, bw, BAR_H);
          }

          // Selection outline
          if (selectedLeaseId === lease.leaseId) {
            ctx.strokeStyle = textPrimary;
            ctx.lineWidth = 2;
            ctx.strokeRect(bx1 - 1, barY - 1, bw + 2, BAR_H + 2);
          }

          // OSIV AFTER_COMMIT dashed boundary marker
          if (lease.osivExtended && lease.txEndOffsetNanos !== null) {
            const txX = toX(lease.txEndOffsetNanos);
            if (txX >= LEFT_GUTTER && txX <= LEFT_GUTTER + plotW) {
              ctx.save();
              ctx.strokeStyle = '#A78BFA';
              ctx.lineWidth = 1.5;
              ctx.setLineDash([3, 2]);
              ctx.beginPath();
              ctx.moveTo(txX, barY - 3);
              ctx.lineTo(txX, barY + BAR_H + 3);
              ctx.stroke();
              ctx.restore();
            }
          }

          // Red triangle lock wait marker
          if (lease.hasLockWait) {
            const mx = bx1 + bw / 2;
            ctx.fillStyle = '#F87171';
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

      hitRectsRef.current = rects;

      // Left gutter drawn on top so panned bars clip cleanly
      ctx.fillStyle = bgGutter;
      ctx.fillRect(0, 0, LEFT_GUTTER, h);
      ctx.strokeStyle = gridColor;
      ctx.lineWidth = 1;
      ctx.beginPath();
      ctx.moveTo(LEFT_GUTTER + 0.5, 0);
      ctx.lineTo(LEFT_GUTTER + 0.5, h);
      ctx.stroke();

      ctx.fillStyle = textMuted;
      ctx.textAlign = 'left';
      ctx.fillText('Failed Acq', 10, TOP_AXIS + FAILED_LANE_H / 2);

      lanes.forEach((lane, idx) => {
        const yTop = TOP_AXIS + FAILED_LANE_H + idx * LANE_H;
        ctx.fillStyle = textPrimary;
        ctx.fillText(
          lane.mysqlConnectionId >= 0 ? `Conn #${lane.mysqlConnectionId}` : `Slot ${lane.slotIndex}`,
          10,
          yTop + LANE_H / 2,
        );
      });

      // Top axis bottom border
      ctx.strokeStyle = gridColor;
      ctx.beginPath();
      ctx.moveTo(0, TOP_AXIS + 0.5);
      ctx.lineTo(w, TOP_AXIS + 0.5);
      ctx.stroke();

      // Brush selection overlay
      if (dragState?.mode === 'brush') {
        const bx = Math.min(dragState.startX, dragState.curX);
        const bw = Math.abs(dragState.curX - dragState.startX);
        ctx.fillStyle = 'rgba(45, 212, 191, 0.18)';
        ctx.fillRect(bx, TOP_AXIS, bw, h - TOP_AXIS);
        ctx.strokeStyle = '#2DD4BF';
        ctx.lineWidth = 1;
        ctx.strokeRect(bx, TOP_AXIS, bw, h - TOP_AXIS);
      }
    });

    return () => window.cancelAnimationFrame(rafId);
  }, [size, computedHeight, lanes, failedAcquires, pollGaps, fromNanos, toNanos, showPollGaps, selectedLeaseId, dragState]);

  const findHit = (clientX: number, clientY: number) => {
    const rect = canvasRef.current?.getBoundingClientRect();
    if (!rect) return null;
    const x = clientX - rect.left;
    const y = clientY - rect.top;
    const hits = hitRectsRef.current;
    for (let i = hits.length - 1; i >= 0; i--) {
      const h = hits[i];
      if (x >= h.x && x <= h.x + Math.max(h.w, 6) && y >= h.y - 4 && y <= h.y + h.h + 4) {
        return { ...h, mx: x, my: y };
      }
    }
    return null;
  };

  const handleWheel = (e: React.WheelEvent) => {
    if (!onRangeChange) return;
    e.preventDefault();
    const rect = canvasRef.current?.getBoundingClientRect();
    if (!rect) return;
    const plotW = Math.max(1, size.width - LEFT_GUTTER - 12);
    const cursorRatio = Math.min(1, Math.max(0, (e.clientX - rect.left - LEFT_GUTTER) / plotW));
    const span = Math.max(1, toNanos - fromNanos);
    const factor = e.deltaY > 0 ? 1.25 : 0.8;
    const nextSpan = Math.max(1_000_000, span * factor);
    const anchor = fromNanos + span * cursorRatio;
    const nextFrom = Math.max(0, anchor - nextSpan * cursorRatio);
    onRangeChange(nextFrom, nextFrom + nextSpan);
  };

  const handleMouseDown = (e: React.MouseEvent) => {
    if (!onRangeChange) return;
    setDragState({
      mode: e.shiftKey ? 'brush' : 'pan',
      startX: e.clientX - (canvasRef.current?.getBoundingClientRect().left ?? 0),
      curX: e.clientX - (canvasRef.current?.getBoundingClientRect().left ?? 0),
      initFrom: fromNanos,
      initTo: toNanos,
    });
  };

  const handleMouseMove = (e: React.MouseEvent) => {
    const rect = canvasRef.current?.getBoundingClientRect();
    if (!rect) return;
    const x = e.clientX - rect.left;
    if (dragState && onRangeChange) {
      setDragState({ ...dragState, curX: x });
      if (dragState.mode === 'pan') {
        const plotW = Math.max(1, size.width - LEFT_GUTTER - 12);
        const dx = x - dragState.startX;
        const span = dragState.initTo - dragState.initFrom;
        const deltaNanos = (dx / plotW) * span;
        const nextFrom = Math.max(0, dragState.initFrom - deltaNanos);
        onRangeChange(nextFrom, nextFrom + span);
      }
      return;
    }
    const hit = findHit(e.clientX, e.clientY);
    setHovered(hit ? { lease: hit.lease, connId: hit.connId, x: hit.mx, y: hit.my } : null);
  };

  const handleMouseUp = (e: React.MouseEvent) => {
    if (dragState) {
      const moved = Math.abs(dragState.curX - dragState.startX);
      if (dragState.mode === 'brush' && moved > 8 && onRangeChange) {
        const plotW = Math.max(1, size.width - LEFT_GUTTER - 12);
        const span = dragState.initTo - dragState.initFrom;
        const x1 = Math.max(LEFT_GUTTER, Math.min(dragState.startX, dragState.curX));
        const x2 = Math.min(LEFT_GUTTER + plotW, Math.max(dragState.startX, dragState.curX));
        const nextFrom = dragState.initFrom + ((x1 - LEFT_GUTTER) / plotW) * span;
        const nextTo = dragState.initFrom + ((x2 - LEFT_GUTTER) / plotW) * span;
        if (nextTo > nextFrom) onRangeChange(nextFrom, nextTo);
      } else if (moved < 5) {
        const hit = findHit(e.clientX, e.clientY);
        if (hit && onSelectLease) onSelectLease(hit.lease.leaseId);
      }
      setDragState(null);
      return;
    }
    const hit = findHit(e.clientX, e.clientY);
    if (hit && onSelectLease) onSelectLease(hit.lease.leaseId);
  };

  return (
    <div ref={containerRef} className="timeline-container" style={{ height: computedHeight }}>
      <canvas
        ref={canvasRef}
        onWheel={handleWheel}
        onMouseDown={handleMouseDown}
        onMouseMove={handleMouseMove}
        onMouseUp={handleMouseUp}
        onMouseLeave={() => {
          setHovered(null);
          setDragState(null);
        }}
        style={{ display: 'block', cursor: dragState?.mode === 'brush' ? 'crosshair' : 'grab' }}
      />
      {hovered && (
        <div
          className="timeline-tooltip"
          style={{
            left: Math.min(size.width - 240, Math.max(8, hovered.x + 12)),
            top: Math.max(8, hovered.y - 10),
          }}
        >
          <div style={{ fontWeight: 700 }} className="mono-num">
            Lease #{hovered.lease.leaseId} · Conn #{hovered.connId}
          </div>
          {hovered.lease.route && (
            <div className="mono" style={{ color: 'var(--text-secondary)', marginTop: 2 }}>
              {hovered.lease.route}
            </div>
          )}
          <div className="mono-num" style={{ marginTop: 4, color: 'var(--text-muted)' }}>
            Wait: {formatNanosAsMs(hovered.lease.startOffsetNanos - hovered.lease.acquireStartNanos)} · Hold:{' '}
            {formatNanosAsMs(hovered.lease.endOffsetNanos - hovered.lease.startOffsetNanos)}
          </div>
          {(hovered.lease.hasLockWait || hovered.lease.osivExtended) && (
            <div style={{ display: 'flex', gap: 4, marginTop: 4 }}>
              {hovered.lease.hasLockWait && <span className="badge badge-error">LOCK</span>}
              {hovered.lease.osivExtended && <span className="badge badge-warn">OSIV</span>}
            </div>
          )}
        </div>
      )}
    </div>
  );
}
