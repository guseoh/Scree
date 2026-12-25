import { useEffect, useMemo, useState } from 'react';
import { Pause, Play, RotateCcw, ZoomIn, ZoomOut } from 'lucide-react';
import { useParams, useSearchParams } from 'react-router-dom';
import { useOverview, useTimeline } from '../api/queries';
import { ErrorBanner, LiveAlertFeed } from '../components/common/CommonBadges';
import { formatAxisTime } from '../components/common/format';
import { LiveKpiStrip } from '../components/layout/LiveKpiStrip';
import { TimelineCanvas } from '../components/timeline/TimelineCanvas';
import type { LiveStreamResult } from '../ws/useLiveCaptureStream';

function parseValidRange(rawFrom: string | null, rawTo: string | null): { from: number; to: number } | null {
  if (rawFrom === null || rawTo === null) return null;
  const from = Number(rawFrom);
  const to = Number(rawTo);
  if (!Number.isFinite(from) || !Number.isFinite(to) || from < 0 || to < from) {
    return null;
  }
  return { from, to: Math.max(from + 1_000_000, to) };
}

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
  const [showPollGaps, setShowPollGaps] = useState(true);
  const routeFilter = searchParams.get('route') ?? '';
  const onlyContended = searchParams.get('onlyContended') === 'true';

  const paramFrom = searchParams.get('fromNanos');
  const paramTo = searchParams.get('toNanos');
  const [range, setRange] = useState<{ from: number; to: number } | null>(() =>
    parseValidRange(paramFrom, paramTo),
  );
  const [debouncedRange, setDebouncedRange] = useState<{ from: number; to: number } | null>(range);

  useEffect(() => {
    const parsed = parseValidRange(paramFrom, paramTo);
    setRange(parsed);
    setDebouncedRange(parsed);
    setAutoScroll(true);
  }, [id, paramFrom, paramTo]);

  useEffect(() => {
    if (live) return;
    const timer = window.setTimeout(() => {
      setDebouncedRange(range);
    }, 120);
    return () => window.clearTimeout(timer);
  }, [range, live]);

  const overviewQuery = useOverview(id);
  const timelineQuery = useTimeline(
    id,
    {
      fromNanos: debouncedRange?.from,
      toNanos: debouncedRange?.to,
      route: routeFilter || undefined,
      onlyContended,
      limit: 2000,
    },
    Boolean(id && !live),
  );

  const routeOptions = useMemo(() => {
    const set = new Set<string>();
    for (const r of overviewQuery.data?.topRoutes ?? []) {
      set.add(`${r.httpMethod} ${r.route}`);
    }
    if (live) {
      for (const lane of liveStream.lanes) {
        for (const lease of lane.leases) {
          if (lease.route) set.add(lease.route);
        }
      }
    }
    return Array.from(set).sort();
  }, [overviewQuery.data, live, liveStream.lanes]);

  const filteredLiveLanes = useMemo(() => {
    if (!live) return [];
    if (!routeFilter && !onlyContended) return liveStream.lanes;
    return liveStream.lanes
      .map((lane) => ({
        ...lane,
        leases: lane.leases.filter((lease) => {
          if (routeFilter && lease.route !== routeFilter) return false;
          if (onlyContended) {
            const waited = lease.startOffsetNanos - lease.acquireStartNanos > 0;
            if (!lease.hasLockWait && !waited) return false;
          }
          return true;
        }),
      }))
      .filter((lane) => lane.leases.length > 0);
  }, [live, liveStream.lanes, routeFilter, onlyContended]);

  const filteredLiveFailed = useMemo(() => {
    if (!live) return [];
    if (!routeFilter) return liveStream.failedAcquires;
    return liveStream.failedAcquires.filter((f) => f.route === routeFilter);
  }, [live, liveStream.failedAcquires, routeFilter]);

  const liveEnd = Math.max(liveStream.maxOffsetNanos, 10_000_000_000);
  const liveStart = Math.max(0, liveEnd - 15_000_000_000);

  const lanes = live ? filteredLiveLanes : timelineQuery.data?.lanes ?? [];
  const failedAcquires = live ? filteredLiveFailed : timelineQuery.data?.failedAcquires ?? [];
  const pollGaps = live ? liveStream.pollGaps : timelineQuery.data?.pollGaps ?? [];

  const fullDuration = Math.max(timelineQuery.data?.captureDurationNanos ?? 0, 1_000_000_000);
  const activeFrom = live
    ? autoScroll
      ? liveStart
      : range?.from ?? liveStart
    : range?.from ?? timelineQuery.data?.window.fromNanos ?? 0;
  const activeTo = live
    ? autoScroll
      ? liveEnd
      : range?.to ?? liveEnd
    : range?.to ?? Math.max(timelineQuery.data?.window.toNanos ?? fullDuration, activeFrom + 1_000_000);

  const applyRange = (nextFrom: number, nextTo: number) => {
    if (live && autoScroll) setAutoScroll(false);
    const safeFrom = Math.max(0, nextFrom);
    setRange({ from: safeFrom, to: Math.max(safeFrom + 1_000_000, nextTo) });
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
    setDebouncedRange(null);
    const next = new URLSearchParams(searchParams);
    next.delete('fromNanos');
    next.delete('toNanos');
    setSearchParams(next, { replace: true });
    if (live) setAutoScroll(true);
  };

  const setSearchParamValue = (key: string, value: string | null) => {
    const next = new URLSearchParams(searchParams);
    if (value) next.set(key, value);
    else next.delete(key);
    setSearchParams(next, { replace: true });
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
                  setRange({ from: liveStart, to: liveEnd });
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
            onChange={(e) => setSearchParamValue('route', e.target.value || null)}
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
              onChange={(e) => setSearchParamValue('onlyContended', e.target.checked ? 'true' : null)}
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

          <button className="btn btn-sm" onClick={() => zoom(0.6)} title="Zoom In" aria-label="Zoom In">
            <ZoomIn size={13} />
          </button>
          <button className="btn btn-sm" onClick={() => zoom(1.5)} title="Zoom Out" aria-label="Zoom Out">
            <ZoomOut size={13} />
          </button>
          <button className="btn btn-sm" onClick={resetZoom} title="Reset Zoom">
            <RotateCcw size={13} /> Reset
          </button>
        </div>
      </div>

      {!live && timelineQuery.error && <ErrorBanner error={timelineQuery.error} />}
      {!live && timelineQuery.data?.truncated && (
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
            <span className="dot" style={{ background: 'var(--cat-wait)', marginRight: 5 }} />
            Acquire Wait
          </span>
          <span>
            <span className="dot" style={{ background: 'var(--cat-jdbc-exec)', marginRight: 5 }} />
            JDBC Execute
          </span>
          <span>
            <span className="dot" style={{ background: 'var(--cat-residual)', marginRight: 5 }} />
            Non-JDBC Residual
          </span>
          <span>
            <span className="dot" style={{ background: 'var(--cat-jdbc-tx)', marginRight: 5 }} />
            Commit / Rollback (dashed: OSIV)
          </span>
          <span>
            <span className="dot" style={{ background: 'var(--cat-jdbc-other)', marginRight: 5 }} />
            JDBC Other
          </span>
          <span>
            <span className="dot" style={{ background: 'var(--cat-lock)', marginRight: 5 }} />
            Lock Wait ▲ / Failed ✕
          </span>
        </div>
      </div>

      {live && <LiveAlertFeed alerts={liveStream.alerts} onClear={liveStream.clearAlerts} />}
    </>
  );
}
