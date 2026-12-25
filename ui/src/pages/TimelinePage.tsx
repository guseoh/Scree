import { useCallback, useEffect, useMemo, useState } from 'react';
import { Pause, Play, RotateCcw, ZoomIn, ZoomOut } from 'lucide-react';
import { useParams, useSearchParams } from 'react-router-dom';
import { useOverview, useTimeline } from '../api/queries';
import { ErrorBanner, LiveAlertFeed } from '../components/common/CommonBadges';
import { formatAxisTime } from '../components/common/format';
import { LiveKpiStrip } from '../components/layout/LiveKpiStrip';
import { TimelineCanvas } from '../components/timeline/TimelineCanvas';
import { TimelineMinimap } from '../components/timeline/TimelineMinimap';
import { computeKeyboardRangeAction, isEditableEventTarget } from '../components/timeline/timelineShortcuts';
import { useI18n } from '../i18n';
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
  const { locale, t } = useI18n();
  const { id } = useParams();
  const [searchParams, setSearchParams] = useSearchParams();
  const live = Boolean(id && isLiveForCapture(id));

  const [autoScroll, setAutoScroll] = useState(true);
  const [showPollGaps, setShowPollGaps] = useState(true);
  const [searchQuery, setSearchQuery] = useState('');
  const routeFilter = searchParams.get('route') ?? '';
  const poolFilter = searchParams.get('pool') ?? '';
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
      pool: poolFilter || undefined,
      onlyContended,
      limit: 2000,
    },
    Boolean(id && !live),
  );
  const availablePools = timelineQuery.data?.availablePools ?? [];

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
            if (!lease.hasLockWait && !lease.osivExtended && !waited) return false;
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

  const applyRange = useCallback(
    (nextFrom: number, nextTo: number) => {
      if (live && autoScroll) setAutoScroll(false);
      const safeFrom = Math.max(0, nextFrom);
      setRange({ from: safeFrom, to: Math.max(safeFrom + 1_000_000, nextTo) });
    },
    [live, autoScroll],
  );

  const zoom = (factor: number) => {
    const span = Math.max(1_000_000, activeTo - activeFrom);
    const center = activeFrom + span / 2;
    const nextSpan = Math.max(1_000_000, span * factor);
    const nextFrom = Math.max(0, center - nextSpan / 2);
    applyRange(nextFrom, nextFrom + nextSpan);
  };

  const resetZoom = useCallback(() => {
    setRange(null);
    setDebouncedRange(null);
    const next = new URLSearchParams(searchParams);
    next.delete('fromNanos');
    next.delete('toNanos');
    setSearchParams(next, { replace: true });
    if (live) setAutoScroll(true);
  }, [live, searchParams, setSearchParams]);

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.ctrlKey || e.metaKey || e.altKey || isEditableEventTarget(e.target)) {
        return;
      }
      const next = computeKeyboardRangeAction(e.key, activeFrom, activeTo, fullDuration);
      if (!next) return;
      e.preventDefault();
      if (next.reset) {
        resetZoom();
      } else {
        applyRange(next.from, next.to);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [activeFrom, activeTo, fullDuration, applyRange, resetZoom]);

  const setSearchParamValue = (key: string, value: string | null) => {
    const next = new URLSearchParams(searchParams);
    if (value) next.set(key, value);
    else next.delete(key);
    setSearchParams(next, { replace: true });
  };

  return (
    <>
      <div className="page-header">
        <h1 className="page-title">{locale === 'ko' ? '타임라인' : 'Timeline'}</h1>
        <span className="mono-num" style={{ fontSize: 12, color: 'var(--text-muted)' }}>
          {formatAxisTime(activeFrom)} → {formatAxisTime(activeTo)}
        </span>
      </div>

      {live && <LiveKpiStrip kpis={liveStream.kpis} connectionState={liveStream.connectionState} />}

      <div className="control-bar">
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
              {autoScroll ? t.pauseAutoScroll : t.resumeLive}
            </button>
          )}

          <select
            className="select select-compact"
            value={routeFilter}
            onChange={(e) => setSearchParamValue('route', e.target.value || null)}
            aria-label={t.allRoutes}
          >
            <option value="">{t.allRoutes}</option>
            {routeOptions.map((r) => (
              <option key={r} value={r}>
                {r}
              </option>
            ))}
          </select>

          {!live && availablePools.length > 1 && (
            <select
              className="select select-compact"
              value={poolFilter}
              onChange={(e) => setSearchParamValue('pool', e.target.value || null)}
              aria-label={locale === 'ko' ? '전체 풀' : 'All Pools'}
            >
              <option value="">{locale === 'ko' ? '전체 풀' : 'All Pools'}</option>
              {availablePools.map((p) => (
                <option key={p} value={p}>
                  {p}
                </option>
              ))}
            </select>
          )}

          <input
            type="search"
            className="input"
            style={{ width: 170, padding: '4px 8px', fontSize: 12 }}
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            placeholder={locale === 'ko' ? 'Lease # / 라우트 강조...' : 'Highlight #lease / route...'}
            aria-label={locale === 'ko' ? 'Lease 또는 라우트 강조 검색' : 'Highlight lease or route'}
          />

          <label style={{ display: 'inline-flex', alignItems: 'center', gap: 5, fontSize: 12, cursor: 'pointer', color: 'var(--text-secondary)' }}>
            <input
              type="checkbox"
              checked={onlyContended}
              onChange={(e) => setSearchParamValue('onlyContended', e.target.checked ? 'true' : null)}
            />
            {t.onlyContended}
          </label>

          <input
            type="search"
            className="input"
            style={{ width: 170, padding: '4px 8px', fontSize: 12 }}
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            placeholder={locale === 'ko' ? 'Lease # / 라우트 강조...' : 'Highlight #lease / route...'}
            aria-label={locale === 'ko' ? 'Lease 또는 라우트 강조 검색' : 'Highlight lease or route'}
          />

          <label style={{ display: 'inline-flex', alignItems: 'center', gap: 5, fontSize: 12, cursor: 'pointer', color: 'var(--text-secondary)' }}>
            <input
              type="checkbox"
              checked={showPollGaps}
              onChange={(e) => setShowPollGaps(e.target.checked)}
            />
            {t.pollGapsToggle}
          </label>
        </div>

        <div className="toolbar">
          <button className="btn btn-sm" onClick={() => zoom(0.6)} title={t.zoomIn} aria-label={t.zoomIn}>
            <ZoomIn size={12} /> {t.zoomIn}
          </button>
          <button className="btn btn-sm" onClick={() => zoom(1.5)} title={t.zoomOut} aria-label={t.zoomOut}>
            <ZoomOut size={12} /> {t.zoomOut}
          </button>
          <button className="btn btn-sm" onClick={resetZoom} title={t.resetZoom}>
            <RotateCcw size={12} /> {t.resetZoom}
          </button>
        </div>
      </div>

      {!live && timelineQuery.error && <ErrorBanner error={timelineQuery.error} />}
      {!live && timelineQuery.data?.truncated && (
        <div className="banner banner-warn">{t.truncatedWarn}</div>
      )}

      {!live && timelineQuery.data && (
        <TimelineMinimap
          lanes={lanes}
          captureDurationNanos={fullDuration}
          fromNanos={activeFrom}
          toNanos={activeTo}
          onRangeChange={applyRange}
        />
      )}

      <TimelineCanvas
        lanes={lanes}
        failedAcquires={failedAcquires}
        pollGaps={pollGaps}
        fromNanos={activeFrom}
        toNanos={activeTo}
        showPollGaps={showPollGaps}
        height={420}
        selectedLeaseId={selectedLeaseId}
        highlightQuery={searchQuery}
        onSelectLease={onSelectLease}
        onRangeChange={applyRange}
      />

      <div className="timeline-legend">
        <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
          <span className="dot" style={{ background: 'var(--cat-wait)' }} />
          {t.legendWait}
        </span>
        <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
          <span className="dot" style={{ background: 'var(--cat-jdbc-exec)' }} />
          {t.legendExec}
        </span>
        <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
          <span className="dot" style={{ background: 'var(--cat-ext-io)' }} />
          {t.legendExtIo}
        </span>
        <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
          <span className="dot" style={{ background: 'var(--cat-residual)' }} />
          {t.legendResidual}
        </span>
        <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
          <span className="dot" style={{ background: 'var(--cat-jdbc-tx)' }} />
          {t.legendTx}
        </span>
        <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
          <span className="dot" style={{ background: 'var(--cat-jdbc-other)' }} />
          {t.legendOther}
        </span>
        <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
          <span className="dot" style={{ background: 'var(--cat-lock)' }} />
          {t.legendLock}
        </span>
        <div className="spacer" />
        <span className="mono" style={{ fontSize: 11 }}>
          {locale === 'ko' ? 'W/S 줌 · A/D 이동 · 0 초기화 · Esc 닫기' : 'W/S zoom · A/D pan · 0 reset · Esc close'}
        </span>
      </div>

      {live && <LiveAlertFeed alerts={liveStream.alerts} onClear={liveStream.clearAlerts} />}
    </>
  );
}
