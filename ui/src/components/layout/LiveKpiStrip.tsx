import { useI18n } from '../../i18n';
import type { LiveKpis } from '../../types/scree';
import type { WsConnectionState } from '../../ws/useLiveCaptureStream';

export function LiveKpiStrip({
  kpis,
  connectionState,
}: {
  kpis: LiveKpis | null;
  connectionState: WsConnectionState;
}) {
  const { t } = useI18n();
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
          ? t.reconnecting
          : connectionState === 'connected'
            ? t.liveStream
            : connectionState.toUpperCase()}
      </span>
      <div className="live-metric">
        <span className="live-metric-label">{t.activeMaxLabel}</span>
        <span className="live-metric-value">
          {kpis ? `${kpis.activeLeases} / ${kpis.maxPoolSize ?? '?'}` : '—'}
        </span>
      </div>
      <div className="live-metric">
        <span className="live-metric-label">{t.elapsedLabel}</span>
        <span className="live-metric-value">{kpis ? `${(kpis.elapsedMs / 1000).toFixed(1)}s` : '—'}</span>
      </div>
      <div className="live-metric">
        <span className="live-metric-label">{t.observedLabel}</span>
        <span className="live-metric-value">{kpis ? kpis.observedEvents.toLocaleString() : '—'}</span>
      </div>
      <div className="live-metric">
        <span className="live-metric-label">{t.droppedLabel}</span>
        <span
          className="live-metric-value"
          style={{ color: kpis && dropped > 0 ? 'var(--status-error)' : 'var(--text-primary)' }}
        >
          {kpis ? dropped.toLocaleString() : '—'}
        </span>
      </div>
      <div className="live-metric">
        <span className="live-metric-label">{t.recentAcqP95}</span>
        <span className="live-metric-value">
          {kpis ? `${kpis.recentAcquireP95Ms.toFixed(1)} ms` : '—'}
        </span>
      </div>
      <div className="live-metric">
        <span className="live-metric-label">{t.recentLeaseP95}</span>
        <span className="live-metric-value">
          {kpis ? `${kpis.recentLeaseP95Ms.toFixed(1)} ms` : '—'}
        </span>
      </div>
      <div className="live-metric">
        <span className="live-metric-label">{t.lockWaitsDelta}</span>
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
