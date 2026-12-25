import { useEffect, useMemo, useState } from 'react';
import { Pause, Play, RotateCcw, ZoomIn, ZoomOut } from 'lucide-react';
import { useParams, useSearchParams } from 'react-router-dom';
import { useOverview, useTimeline } from '../api/queries';
import { ErrorBanner, LiveAlertFeed } from '../components/common/CommonBadges';
import { formatAxisTime } from '../components/common/format';
import { LiveKpiStrip } from '../components/layout/LiveKpiStrip';
import { TimelineCanvas } from '../components/timeline/TimelineCanvas';
import type { LiveStreamResult } from '../ws/useLiveCaptureStream';

export function TimelinePage({
  isLiveForCapture,
  liveStream,
  selectedLeaseId,
  onSelectLease,
}: {
  isLiveForCapture: (captureId: string) => boolean;
  liveStream: LiveStreamResult;
  selectedLeaseId: number | null;
  onSelectLease: (leaseId: number) => void;
}) {
  const { id } = useParams();
  const [searchParams, setSearchParams] = useSearchParams();
  const live = Boolean(id && isLiveForCapture(id));

  const [autoScroll, setAutoScroll] = useState(true);
  const [onlyContended, setOnlyContended] = useState(searchParams.get('onlyContended') === 'true');
  const [showPollGaps, setShowPollGaps] = useState(true);
  const routeFilter = searchParams.get('route') ?? '';

  const paramFrom = searchParams.get('fromNanos');
  const paramTo = searchParams.get('toNanos');
  const [range, setRange] = useState<{ from: number; to: number } | null>(() => {
    if (paramFrom !== null && paramTo !== null) {
      return { from: Number(paramFrom), to: Number(paramTo) };
    }
    return null;
  });

  useEffect(() => {
    if (paramFrom !== null && paramTo !== null) {
      setRange({ from: Number(paramFrom), to: Number(paramTo) });
    }
  }, [paramFrom, paramTo]);

  const overviewQuery = useOverview(id);
  const timelineQuery = useTimeline(
    id,
    {
      fromNanos: range?.from,
      toNanos: range?.to,
      route: routeFilter || undefined,
      onlyContended,
      limit: 2000,
    },
    Boolean(id && (!live || !autoScroll)),
  );

  const routeOptions = useMemo(() => {
    const routes = overviewQuery.data?.topRoutes ?? [];
    return routes.map((r) => `${r.httpMethod} ${r.route}`);
  }, [overviewQuery.data]);

  const liveEnd = Math.max(liveStream.maxOffsetNanos, 10_000_000_000);
  const liveStart = Math.max(0, liveEnd - 15_000_000_000);

  const usingLiveBuffer = live && autoScroll;
  const lanes = usingLiveBuffer ? liveStream.lanes : timelineQuery.data?.lanes ?? [];
  const failedAcquires = usingLiveBuffer
    ? liveStream.failedAcquires
    : timelineQuery.data?.failedAcquires ?? [];
  const pollGaps = usingLiveBuffer ? liveStream.pollGaps : timelineQuery.data?.pollGaps ?? [];

  const fullDuration = Math.max(timelineQuery.data?.captureDurationNanos ?? 0, 1_000_000_000);
  const activeFrom = usingLiveBuffer ? liveStart : range?.from ?? timelineQuery.data?.window.fromNanos ?? 0;
  const activeTo = usingLiveBuffer
    ? liveEnd
    : range?.to ?? Math.max(timelineQuery.data?.window.toNanos ?? fullDuration, activeFrom + 1_000_000);

  const applyRange = (nextFrom: number, nextTo: number) => {
    if (usingLiveBuffer) setAutoScroll(false);
    setRange({ from: Math.max(0, nextFrom), to: Math.max(nextFrom + 1_000_000, nextTo) });
  };

  const zoom = (factor: number) => {
    const span = Math.max(1_000_000, activeTo - activeFrom);
    const center = activeFrom + span / 2;
    const nextSpan = Math.max(1_000_000, span * factor);
    const nextFrom = Math.max(0, center - nextSpan / 2);
    applyRange(nextFrom, nextFrom + nextSpan);
  };

  const resetZoom = () => {
    setRange(null);
    const next = new URLSearchParams(searchParams);
    next.delete('fromNanos');
    next.delete('toNanos');
    setSearchParams(next, { replace: true });
    if (live) setAutoScroll(true);
  };

  return (
    <>
      <div className="page-header">
        <div>
          <h1 className="page-title">Pool Slot Timeline</h1>
          <p className="page-subtitle">
            Canvas 2D physical connection lanes · Wheel to zoom · Drag to pan · Shift+Drag to brush zoom
          </p>
        </div>
        <div className="mono-num" style={{ color: 'var(--text-muted)', fontSize: 12 }}>
          Window: {formatAxisTime(activeFrom)} → {formatAxisTime(activeTo)}
        </div>
      </div>

      {live && <LiveKpiStrip kpis={liveStream.kpis} connectionState={liveStream.connectionState} />}

      <div className="card" style={{ padding: 10 }}>
        <div className="toolbar">
          {live && (
            <button
              className={`btn btn-sm ${autoScroll ? 'btn-primary' : ''}`}
              onClick={() => {
                if (autoScroll) {
                  setAutoScroll(false);
                } else {
                  setRange(null);
                  setAutoScroll(true);
                }
              }}
            >
              {autoScroll ? <Pause size={12} /> : <Play size={12} />}
              {autoScroll ? 'Pause Auto-Scroll' : 'Resume Live'}
            </button>
          )}

          <select
            className="select"
            value={routeFilter}
            onChange={(e) => {
              const next = new URLSearchParams(searchParams);
              if (e.target.value) next.set('route', e.target.value);
              else next.delete('route');
              setSearchParams(next, { replace: true });
            }}
            aria-label="Filter by route"
          >
            <option value="">All Routes</option>
            {routeOptions.map((r) => (
              <option key={r} value={r}>
                {r}
              </option>
            ))}
          </select>

          <label style={{ display: 'inline-flex', alignItems: 'center', gap: 5, fontSize: 12 }}>
            <input
              type="checkbox"
              checked={onlyContended}
              onChange={(e) => setOnlyContended(e.target.checked)}
            />
            Only Contended
          </label>

          <label style={{ display: 'inline-flex', alignItems: 'center', gap: 5, fontSize: 12 }}>
            <input
              type="checkbox"
              checked={showPollGaps}
              onChange={(e) => setShowPollGaps(e.target.checked)}
            />
            Poll Gaps
          </label>

          <div className="spacer" />

          <button className="btn btn-sm" onClick={() => zoom(0.6)} title="Zoom In">
            <ZoomIn size={13} />
          </button>
          <button className="btn btn-sm" onClick={() => zoom(1.5)} title="Zoom Out">
            <ZoomOut size={13} />
          </button>
          <button className="btn btn-sm" onClick={resetZoom} title="Reset Zoom">
            <RotateCcw size={13} /> Reset
          </button>
        </div>
      </div>

      {!usingLiveBuffer && timelineQuery.error && <ErrorBanner error={timelineQuery.error} />}
      {!usingLiveBuffer && timelineQuery.data?.truncated && (
        <div className="banner banner-warn">
          Window truncated to 2,000 leases. Zoom in or filter by route to view every slice.
        </div>
      )}

      <TimelineCanvas
        lanes={lanes}
        failedAcquires={failedAcquires}
        pollGaps={pollGaps}
        fromNanos={activeFrom}
        toNanos={activeTo}
        showPollGaps={showPollGaps}
        height={400}
        selectedLeaseId={selectedLeaseId}
        onSelectLease={onSelectLease}
        onRangeChange={applyRange}
      />

      <div className="card" style={{ padding: '10px 14px' }}>
        <div className="toolbar" style={{ fontSize: 11, color: 'var(--text-secondary)', gap: 16 }}>
          <span>
            <span className="dot" style={{ background: '#FACC15', marginRight: 5 }} />
            Acquire Wait
          </span>
          <span>
            <span className="dot" style={{ background: '#2DD4BF', marginRight: 5 }} />
            JDBC Execute
          </span>
          <span>
            <span className="dot" style={{ background: '#FB923C', marginRight: 5 }} />
            Non-JDBC Residual
          </span>
          <span>
            <span className="dot" style={{ background: '#A78BFA', marginRight: 5 }} />
            Commit / Rollback (dashed: OSIV)
          </span>
          <span>
            <span className="dot" style={{ background: '#64748B', marginRight: 5 }} />
            JDBC Other
          </span>
          <span>
            <span className="dot" style={{ background: '#F87171', marginRight: 5 }} />
            Lock Wait ▲ / Failed ✕
          </span>
        </div>
      </div>

      {live && <LiveAlertFeed alerts={liveStream.alerts} onClear={liveStream.clearAlerts} />}
    </>
  );
}
