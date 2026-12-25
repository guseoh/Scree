import type { LiveKpis } from '../../types/scree';
import type { WsConnectionState } from '../../ws/useLiveCaptureStream';

export function LiveKpiStrip({
  kpis,
  connectionState,
}: {
  kpis: LiveKpis | null;
  connectionState: WsConnectionState;
}) {
  const dropped = kpis?.droppedEvents ?? 0;
  const dotColor =
    connectionState === 'connected'
      ? 'var(--status-live)'
      : connectionState === 'reconnecting' || connectionState === 'connecting'
        ? 'var(--cat-wait)'
        : connectionState === 'closed'
          ? 'var(--status-error)'
          : 'var(--text-muted)';
  const badgeClass =
    connectionState === 'connected'
      ? 'badge-live'
      : connectionState === 'reconnecting' || connectionState === 'connecting'
        ? 'badge-warn'
        : connectionState === 'closed'
          ? 'badge-error'
          : 'badge-muted';

  return (
    <div className="live-strip">
      <span className={`badge ${badgeClass}`}>
        <span
          className={`dot${connectionState === 'connected' || connectionState === 'reconnecting' ? ' dot-pulse' : ''}`}
          style={{ background: dotColor }}
        />
        {connectionState === 'reconnecting'
          ? 'Reconnecting...'
          : connectionState === 'connected'
            ? 'LIVE STREAM'
            : connectionState.toUpperCase()}
      </span>
      <div className="live-metric">
        <span className="live-metric-label">Active / Max Pool</span>
        <span className="live-metric-value">
          {kpis ? `${kpis.activeLeases} / ${kpis.maxPoolSize ?? '?'}` : '—'}
        </span>
      </div>
      <div className="live-metric">
        <span className="live-metric-label">Elapsed</span>
        <span className="live-metric-value">{kpis ? `${(kpis.elapsedMs / 1000).toFixed(1)}s` : '—'}</span>
      </div>
      <div className="live-metric">
        <span className="live-metric-label">Observed</span>
        <span className="live-metric-value">{kpis ? kpis.observedEvents.toLocaleString() : '—'}</span>
      </div>
      <div className="live-metric">
        <span className="live-metric-label">Dropped</span>
        <span
          className="live-metric-value"
          style={{ color: kpis && dropped > 0 ? 'var(--status-error)' : 'var(--text-primary)' }}
        >
          {kpis ? dropped.toLocaleString() : '—'}
        </span>
      </div>
      <div className="live-metric">
        <span className="live-metric-label">Recent Acquire P95</span>
        <span className="live-metric-value">
          {kpis ? `${kpis.recentAcquireP95Ms.toFixed(1)} ms` : '—'}
        </span>
      </div>
      <div className="live-metric">
        <span className="live-metric-label">Recent Lease P95</span>
        <span className="live-metric-value">
          {kpis ? `${kpis.recentLeaseP95Ms.toFixed(1)} ms` : '—'}
        </span>
      </div>
      <div className="live-metric">
        <span className="live-metric-label">Lock Waits Δ</span>
        <span
          className="live-metric-value"
          style={{ color: (kpis?.lockWaitsDelta ?? 0) > 0 ? 'var(--cat-lock)' : 'var(--text-primary)' }}
        >
          {kpis ? kpis.lockWaitsDelta : '—'}
        </span>
      </div>
    </div>
  );
}
