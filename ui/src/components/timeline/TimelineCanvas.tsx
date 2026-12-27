import { useEffect, useMemo, useRef, useState } from 'react';
import { useI18n } from '../../i18n';
import type { FailedAcquire, PollGap, TimelineLane, TimelineLease } from '../../types/scree';
import { formatNanosAsMs, resolveCanvasPalette, type CanvasPalette } from '../common/format';
import {
  createHatchPattern,
  FAILED_LANE_H,
  findHitRect,
  LANE_H,
  LEFT_GUTTER,
  renderTimeline,
  TOP_AXIS,
  type HitRect,
} from './timelineRenderer';

interface DragState {
  pointerId: number;
  mode: 'pan' | 'brush';
  startX: number;
  curX: number;
  initFrom: number;
  initTo: number;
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
  highlightQuery,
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
  highlightQuery?: string;
  onSelectLease?: (leaseId: number) => void;
  onRangeChange?: (nextFrom: number, nextTo: number) => void;
}) {
  const { t } = useI18n();
  const containerRef = useRef<HTMLDivElement>(null);
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const hitRectsRef = useRef<HitRect[]>([]);
  const hatchCacheRef = useRef<{ key: string; pattern: CanvasPattern | null }>({
    key: '',
    pattern: null,
  });

  const [width, setWidth] = useState(900);
  const [palette, setPalette] = useState<CanvasPalette>(() => resolveCanvasPalette());
  const [hovered, setHovered] = useState<{
    lease: TimelineLease;
    connId: number;
    x: number;
    y: number;
  } | null>(null);
  const [dragState, setDragState] = useState<DragState | null>(null);

  const rangeRef = useRef({ fromNanos, toNanos, width, onRangeChange });
  rangeRef.current = { fromNanos, toNanos, width, onRangeChange };

  const computedHeight = useMemo(
    () => Math.max(height, TOP_AXIS + FAILED_LANE_H + lanes.length * LANE_H + 16),
    [height, lanes.length],
  );

  // Width-only ResizeObserver (never re-subscribes when lane count changes height)
  useEffect(() => {
    const el = containerRef.current;
    if (!el) return;
    const obs = new ResizeObserver((entries) => {
      const rect = entries[0]?.contentRect;
      if (rect && rect.width > 0) {
        const nextW = Math.floor(rect.width);
        setWidth((prev) => (prev === nextW ? prev : nextW));
      }
    });
    obs.observe(el);
    return () => obs.disconnect();
  }, []);

  // Theme observer resolves CSS variables for Canvas 2D immediately on theme toggle
  useEffect(() => {
    const obs = new MutationObserver(() => {
      setPalette(resolveCanvasPalette());
    });
    obs.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
    return () => obs.disconnect();
  }, []);

  // Native non-passive wheel listener so e.preventDefault() works without console warnings
  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const onWheel = (e: WheelEvent) => {
      const { fromNanos: curFrom, toNanos: curTo, width: curW, onRangeChange: cb } = rangeRef.current;
      if (!cb) return;
      e.preventDefault();
      const rect = canvas.getBoundingClientRect();
      const plotW = Math.max(1, curW - LEFT_GUTTER - 12);
      const cursorRatio = Math.min(1, Math.max(0, (e.clientX - rect.left - LEFT_GUTTER) / plotW));
      const span = Math.max(1, curTo - curFrom);
      const factor = e.deltaY > 0 ? 1.25 : 0.8;
      const nextSpan = Math.max(1_000_000, span * factor);
      const anchor = curFrom + span * cursorRatio;
      const nextFrom = Math.max(0, anchor - nextSpan * cursorRatio);
      cb(nextFrom, nextFrom + nextSpan);
    };
    canvas.addEventListener('wheel', onWheel, { passive: false });
    return () => canvas.removeEventListener('wheel', onWheel);
  }, []);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    const rafId = window.requestAnimationFrame(() => {
      const dpr = window.devicePixelRatio || 1;
      const w = width;
      const h = computedHeight;
      canvas.width = Math.max(1, Math.floor(w * dpr));
      canvas.height = Math.max(1, Math.floor(h * dpr));
      canvas.style.width = `${w}px`;
      canvas.style.height = `${h}px`;
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

      const hatchKey = `${palette.hatchBg}|${palette.hatchStroke}`;
      if (hatchCacheRef.current.key !== hatchKey) {
        hatchCacheRef.current = {
          key: hatchKey,
          pattern: createHatchPattern(ctx, palette),
        };
      }

      hitRectsRef.current = renderTimeline({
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
        dragState: dragState ? { mode: dragState.mode, startX: dragState.startX, curX: dragState.curX } : null,
        palette,
        hatchPattern: hatchCacheRef.current.pattern,
      });
    });

    return () => window.cancelAnimationFrame(rafId);
  }, [
    width,
    computedHeight,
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
  ]);

  const locateHit = (clientX: number, clientY: number) => {
    const rect = canvasRef.current?.getBoundingClientRect();
    if (!rect) return null;
    return findHitRect(hitRectsRef.current, clientX - rect.left, clientY - rect.top);
  };

  const handlePointerDown = (e: React.PointerEvent<HTMLCanvasElement>) => {
    if (e.button !== 0) return;
    if (!onRangeChange) {
      const hit = locateHit(e.clientX, e.clientY);
      if (hit && onSelectLease) onSelectLease(hit.lease.leaseId);
      return;
    }
    const rect = e.currentTarget.getBoundingClientRect();
    const x = e.clientX - rect.left;
    e.currentTarget.setPointerCapture(e.pointerId);
    setDragState({
      pointerId: e.pointerId,
      mode: e.shiftKey ? 'brush' : 'pan',
      startX: x,
      curX: x,
      initFrom: fromNanos,
      initTo: toNanos,
    });
  };

  const handlePointerMove = (e: React.PointerEvent<HTMLCanvasElement>) => {
    const rect = e.currentTarget.getBoundingClientRect();
    const x = e.clientX - rect.left;
    if (dragState && dragState.pointerId === e.pointerId && onRangeChange) {
      setDragState({ ...dragState, curX: x });
      if (dragState.mode === 'pan') {
        const plotW = Math.max(1, width - LEFT_GUTTER - 12);
        const dx = x - dragState.startX;
        const span = dragState.initTo - dragState.initFrom;
        const deltaNanos = (dx / plotW) * span;
        const nextFrom = Math.max(0, dragState.initFrom - deltaNanos);
        onRangeChange(nextFrom, nextFrom + span);
      }
      return;
    }
    const hit = locateHit(e.clientX, e.clientY);
    setHovered(hit ? { lease: hit.lease, connId: hit.connId, x: hit.mx, y: hit.my } : null);
  };

  const finishPointer = (e: React.PointerEvent<HTMLCanvasElement>, cancelled: boolean) => {
    if (e.currentTarget.hasPointerCapture(e.pointerId)) {
      e.currentTarget.releasePointerCapture(e.pointerId);
    }
    if (!dragState || dragState.pointerId !== e.pointerId) return;
    if (!cancelled) {
      const moved = Math.abs(dragState.curX - dragState.startX);
      if (dragState.mode === 'brush' && moved > 8 && onRangeChange) {
        const plotW = Math.max(1, width - LEFT_GUTTER - 12);
        const span = dragState.initTo - dragState.initFrom;
        const x1 = Math.max(LEFT_GUTTER, Math.min(dragState.startX, dragState.curX));
        const x2 = Math.min(LEFT_GUTTER + plotW, Math.max(dragState.startX, dragState.curX));
        const nextFrom = dragState.initFrom + ((x1 - LEFT_GUTTER) / plotW) * span;
        const nextTo = dragState.initFrom + ((x2 - LEFT_GUTTER) / plotW) * span;
        if (nextTo > nextFrom) onRangeChange(nextFrom, nextTo);
      } else if (moved < 5) {
        const hit = locateHit(e.clientX, e.clientY);
        if (hit && onSelectLease) onSelectLease(hit.lease.leaseId);
      }
    }
    setDragState(null);
  };

  const cursor = onRangeChange
    ? dragState?.mode === 'brush'
      ? 'crosshair'
      : dragState?.mode === 'pan'
        ? 'grabbing'
        : 'grab'
    : hovered
      ? 'pointer'
      : 'default';

  const tooltipLeft = hovered
    ? hovered.x + 260 > width
      ? Math.max(8, hovered.x - 252)
      : Math.max(8, hovered.x + 12)
    : 0;
  const tooltipTop = hovered
    ? Math.min(Math.max(8, computedHeight - 108), Math.max(8, hovered.y - 10))
    : 0;

  return (
    <div ref={containerRef} className="timeline-container" style={{ height: computedHeight }}>
      <canvas
        ref={canvasRef}
        onPointerDown={handlePointerDown}
        onPointerMove={handlePointerMove}
        onPointerUp={(e) => finishPointer(e, false)}
        onPointerCancel={(e) => finishPointer(e, true)}
        onLostPointerCapture={() => setDragState(null)}
        onPointerLeave={() => {
          if (!dragState) setHovered(null);
        }}
        style={{ display: 'block', cursor, touchAction: 'none' }}
      />
      {hovered && (
        <div
          className="timeline-tooltip"
          style={{
            left: tooltipLeft,
            top: tooltipTop,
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
          {(hovered.lease.hasLockWait || hovered.lease.osivExtended || hovered.lease.postTxIdleHold) && (
            <div style={{ display: 'flex', gap: 4, marginTop: 4 }}>
              {hovered.lease.hasLockWait && <span className="badge badge-error">LOCK</span>}
              {hovered.lease.osivExtended && <span className="badge badge-warn">OSIV</span>}
              {hovered.lease.postTxIdleHold && <span className="badge badge-muted">{t.badgePostTxIdle}</span>}
            </div>
          )}
        </div>
      )}
    </div>
  );
}
