import { useId } from 'react';
import type { AttributionCategory } from '../../types/scree';
import { categoryColor, categoryLabel, formatPercent } from './format';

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

export interface AttributionBarSegment {
  category: AttributionCategory;
  ratio: number;
  detailText: string;
}

export function AttributionBar({
  segments,
  height = 28,
  ariaLabel = 'Exclusive attribution stacked bar',
}: {
  segments: AttributionBarSegment[];
  height?: number;
  ariaLabel?: string;
}) {
  const patternId = useId();
  let xPct = 0;

  return (
    <svg width="100%" height={height} role="img" aria-label={ariaLabel} style={{ display: 'block', borderRadius: 4 }}>
      <defs>
        <pattern id={patternId} width="8" height="8" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
          <rect width="8" height="8" fill="var(--cat-unknown)" fillOpacity="0.35" />
          <line x1="0" y1="0" x2="0" y2="8" stroke="var(--text-muted)" strokeWidth="2" />
        </pattern>
      </defs>
      {segments.map((seg) => {
        const wPct = Math.max(0, seg.ratio * 100);
        const rect = (
          <rect
            key={seg.category}
            x={`${xPct}%`}
            y={0}
            width={`${wPct}%`}
            height={height}
            fill={seg.category === 'UNKNOWN' ? `url(#${patternId})` : categoryColor(seg.category)}
          >
            <title>{`${categoryLabel(seg.category)}: ${formatPercent(seg.ratio)} (${seg.detailText})`}</title>
          </rect>
        );
        xPct += wPct;
        return rect;
      })}
    </svg>
  );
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
        {alerts.map((a) => {
          const badgeClass =
            a.severity === 'ERROR'
              ? 'badge-error'
              : a.severity === 'WARN'
                ? 'badge-warn'
                : 'badge-ok';
          return (
            <div key={`${a.seq}-${a.code}`} className={`alert-item ${a.severity}`}>
              <div>
                <strong>{a.code}</strong>
                <span className="mono-num" style={{ marginLeft: 8, color: 'var(--text-muted)' }}>
                  @{(a.atOffsetNanos / 1_000_000_000).toFixed(2)}s
                </span>
                <div style={{ color: 'var(--text-secondary)', marginTop: 2 }}>{a.message}</div>
              </div>
              <span className={`badge ${badgeClass}`}>{a.severity}</span>
            </div>
          );
        })}
      </div>
    </div>
  );
}
