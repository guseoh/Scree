import { useEffect, useRef, useState } from 'react';
import type { TimelineLane } from '../../types/scree';
import { resolveCanvasPalette, type CanvasPalette } from '../common/format';
import { LEFT_GUTTER } from './timelineRenderer';

const MINIMAP_H = 42;

interface MinimapDrag {
  pointerId: number;
  mode: 'move' | 'brush';
  startX: number;
  initFrom: number;
  initTo: number;
}

export function TimelineMinimap({
  lanes,
  captureDurationNanos,
  fromNanos,
  toNanos,
  onRangeChange,
}: {
  lanes: TimelineLane[];
  captureDurationNanos: number;
  fromNanos: number;
  toNanos: number;
  onRangeChange: (nextFrom: number, nextTo: number) => void;
}) {
  const containerRef = useRef<HTMLDivElement>(null);
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const [width, setWidth] = useState(900);
  const [palette, setPalette] = useState<CanvasPalette>(() => resolveCanvasPalette());
  const dragRef = useRef<MinimapDrag | null>(null);

  const totalDur = Math.max(captureDurationNanos, toNanos, 1_000_000);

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

  useEffect(() => {
    const obs = new MutationObserver(() => setPalette(resolveCanvasPalette()));
    obs.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
    return () => obs.disconnect();
  }, []);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    const rafId = window.requestAnimationFrame(() => {
      const dpr = window.devicePixelRatio || 1;
      canvas.width = Math.max(1, Math.floor(width * dpr));
      canvas.height = Math.max(1, Math.floor(MINIMAP_H * dpr));
      canvas.style.width = `${width}px`;
      canvas.style.height = `${MINIMAP_H}px`;
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

      ctx.fillStyle = palette.bgGutter;
      ctx.fillRect(0, 0, width, MINIMAP_H);

      const plotW = Math.max(1, width - LEFT_GUTTER - 12);
      const toX = (ns: number) => LEFT_GUTTER + (Math.min(totalDur, Math.max(0, ns)) / totalDur) * plotW;

      // Left gutter label
      ctx.fillStyle = palette.textMuted;
      ctx.font = '10px "JetBrains Mono", ui-monospace, monospace';
      ctx.textBaseline = 'middle';
      ctx.textAlign = 'left';
      ctx.fillText('Overview', 10, MINIMAP_H / 2);

      // Divider
      ctx.strokeStyle = palette.gridColor;
      ctx.lineWidth = 1;
      ctx.beginPath();
      ctx.moveTo(LEFT_GUTTER + 0.5, 0);
      ctx.lineTo(LEFT_GUTTER + 0.5, MINIMAP_H);
      ctx.stroke();

      // Plot background
      ctx.fillStyle = palette.bgCanvas;
      ctx.fillRect(LEFT_GUTTER + 1, 2, plotW, MINIMAP_H - 4);

      // Draw micro lease bars per lane
      const laneCount = Math.max(1, lanes.length);
      const usableH = MINIMAP_H - 10;
      const rowH = Math.max(2, Math.min(6, usableH / laneCount));
      lanes.forEach((lane, idx) => {
        const y = 5 + (idx / laneCount) * usableH;
        for (const lease of lane.leases) {
          const x1 = toX(lease.startOffsetNanos);
          const x2 = toX(lease.endOffsetNanos);
          ctx.fillStyle = lease.hasLockWait
            ? palette.catLock
            : lease.osivExtended
              ? palette.catJdbcTx
              : palette.catJdbcExec;
          ctx.fillRect(x1, y, Math.max(1.5, x2 - x1), Math.max(1.5, rowH - 1));
        }
      });

      // Shaded regions outside active viewport
      const vx1 = toX(fromNanos);
      const vx2 = Math.max(vx1 + 6, toX(toNanos));
      ctx.fillStyle = 'rgba(0, 0, 0, 0.42)';
      if (vx1 > LEFT_GUTTER) {
        ctx.fillRect(LEFT_GUTTER, 0, vx1 - LEFT_GUTTER, MINIMAP_H);
      }
      if (vx2 < LEFT_GUTTER + plotW) {
        ctx.fillRect(vx2, 0, LEFT_GUTTER + plotW - vx2, MINIMAP_H);
      }

      // Active viewport frame
      ctx.strokeStyle = palette.accentPrimary;
      ctx.lineWidth = 1.5;
      ctx.strokeRect(vx1 + 0.5, 1.5, Math.max(6, vx2 - vx1) - 1, MINIMAP_H - 3);
    });

    return () => window.cancelAnimationFrame(rafId);
  }, [width, lanes, totalDur, fromNanos, toNanos, palette]);

  const xToNanos = (clientX: number) => {
    const rect = canvasRef.current?.getBoundingClientRect();
    if (!rect) return 0;
    const plotW = Math.max(1, width - LEFT_GUTTER - 12);
    const ratio = Math.min(1, Math.max(0, (clientX - rect.left - LEFT_GUTTER) / plotW));
    return ratio * totalDur;
  };

  const handlePointerDown = (e: React.PointerEvent<HTMLCanvasElement>) => {
    if (e.button !== 0) return;
    const rect = e.currentTarget.getBoundingClientRect();
    const x = e.clientX - rect.left;
    if (x < LEFT_GUTTER) return;
    e.currentTarget.setPointerCapture(e.pointerId);

    const clickedNs = xToNanos(e.clientX);
    const insideWindow = clickedNs >= fromNanos && clickedNs <= toNanos;
    if (insideWindow) {
      dragRef.current = {
        pointerId: e.pointerId,
        mode: 'move',
        startX: x,
        initFrom: fromNanos,
        initTo: toNanos,
      };
    } else {
      const span = Math.max(1_000_000, toNanos - fromNanos);
      const nextFrom = Math.max(0, Math.min(totalDur - span, clickedNs - span / 2));
      onRangeChange(nextFrom, nextFrom + span);
      dragRef.current = {
        pointerId: e.pointerId,
        mode: 'move',
        startX: x,
        initFrom: nextFrom,
        initTo: nextFrom + span,
      };
    }
  };

  const handlePointerMove = (e: React.PointerEvent<HTMLCanvasElement>) => {
    const st = dragRef.current;
    if (!st || st.pointerId !== e.pointerId) return;
    const rect = e.currentTarget.getBoundingClientRect();
    const x = e.clientX - rect.left;
    const plotW = Math.max(1, width - LEFT_GUTTER - 12);
    const dx = x - st.startX;
    const span = st.initTo - st.initFrom;
    const deltaNs = (dx / plotW) * totalDur;
    const nextFrom = Math.max(0, Math.min(totalDur - span, st.initFrom + deltaNs));
    onRangeChange(nextFrom, nextFrom + span);
  };

  const handlePointerEnd = (e: React.PointerEvent<HTMLCanvasElement>) => {
    if (e.currentTarget.hasPointerCapture(e.pointerId)) {
      e.currentTarget.releasePointerCapture(e.pointerId);
    }
    if (dragRef.current?.pointerId === e.pointerId) {
      dragRef.current = null;
    }
  };

  return (
    <div
      ref={containerRef}
      style={{
        height: MINIMAP_H,
        borderRadius: 8,
        border: '1px solid var(--border-subtle)',
        overflow: 'hidden',
        background: 'var(--bg-surface)',
      }}
    >
      <canvas
        ref={canvasRef}
        aria-label="Timeline minimap scrubber"
        onPointerDown={handlePointerDown}
        onPointerMove={handlePointerMove}
        onPointerUp={handlePointerEnd}
        onPointerCancel={handlePointerEnd}
        onLostPointerCapture={() => {
          dragRef.current = null;
        }}
        style={{ display: 'block', cursor: 'ew-resize', touchAction: 'none' }}
      />
    </div>
  );
}
