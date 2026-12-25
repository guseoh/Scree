import type { AttributionCategory } from '../../types/scree';
import { categoryColor, categoryLabel } from './format';

export function CompletenessBadge({ status, completeness }: { status?: string; completeness?: string }) {
  if (status === 'CAPTURING') {
    return (
      <span className="badge badge-live">
        <span className="dot dot-pulse" style={{ background: 'var(--status-live)' }} />
        LIVE
      </span>
    );
  }
  if (completeness === 'COMPLETE') {
    return <span className="badge badge-ok">COMPLETE</span>;
  }
  return <span className="badge badge-warn">{completeness ?? 'INCOMPLETE'}</span>;
}

export function AttributionPill({ category }: { category: AttributionCategory }) {
  return (
    <span className="badge badge-muted">
      <span
        className="dot"
        style={{
          background: categoryColor(category),
          borderRadius: 2,
        }}
      />
      {categoryLabel(category)}
    </span>
  );
}

export function DurationText({ nanos, ms, digits = 2 }: { nanos?: number; ms?: number; digits?: number }) {
  const val = nanos !== undefined ? nanos / 1_000_000 : ms;
  return <span className="mono-num">{val === undefined ? '—' : `${val.toFixed(digits)} ms`}</span>;
}

export function ErrorBanner({ error }: { error: unknown }) {
  if (!error) return null;
  const message = error instanceof Error ? error.message : String(error);
  return (
    <div className="banner banner-error" role="alert">
      <span>{message}</span>
    </div>
  );
}

export function LiveAlertFeed({
  alerts,
  onClear,
}: {
  alerts: Array<{ seq: number; severity: string; code: string; message: string; atOffsetNanos: number }>;
  onClear: () => void;
}) {
  if (alerts.length === 0) return null;
  return (
    <div className="card">
      <div className="card-title">
        <span>Live Alerts ({alerts.length})</span>
        <button className="btn btn-sm" onClick={onClear}>
          Clear
        </button>
      </div>
      <div className="alert-feed">
        {alerts.map((a) => (
          <div key={`${a.seq}-${a.code}`} className={`alert-item ${a.severity}`}>
            <div>
              <strong>{a.code}</strong>
              <span className="mono-num" style={{ marginLeft: 8, color: 'var(--text-muted)' }}>
                @{(a.atOffsetNanos / 1_000_000_000).toFixed(2)}s
              </span>
              <div style={{ color: 'var(--text-secondary)', marginTop: 2 }}>{a.message}</div>
            </div>
            <span className={`badge ${a.severity === 'WARN' ? 'badge-warn' : 'badge-ok'}`}>{a.severity}</span>
          </div>
        ))}
      </div>
    </div>
  );
}
