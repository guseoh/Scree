import { useId } from 'react';
import { Sparkles } from 'lucide-react';
import { useI18n } from '../../i18n';
import type { AttributionCategory } from '../../types/scree';
import { categoryColor, formatPercent } from './format';

export function CompletenessBadge({ status, completeness }: { status?: string; completeness?: string }) {
  const { t } = useI18n();
  if (status === 'CAPTURING') {
    return (
      <span className="badge badge-live">
        <span className="dot dot-pulse" style={{ background: 'var(--status-live)' }} />
        {t.live}
      </span>
    );
  }
  if (completeness === 'COMPLETE') {
    return <span className="badge badge-ok">{t.complete}</span>;
  }
  return <span className="badge badge-warn">{completeness === 'INCOMPLETE' ? t.incomplete : (completeness ?? t.incomplete)}</span>;
}

export function AttributionPill({ category }: { category: AttributionCategory }) {
  const { catLabel } = useI18n();
  return (
    <span className="badge badge-muted">
      <span
        className="dot"
        style={{
          background: categoryColor(category),
          borderRadius: 2,
        }}
      />
      {catLabel(category)}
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
  const { catLabel } = useI18n();
  const patternId = useId();
  let xPct = 0;

  return (
    <svg width="100%" height={height} role="img" aria-label={ariaLabel} style={{ display: 'block', borderRadius: 6 }}>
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
            <title>{`${catLabel(seg.category)}: ${formatPercent(seg.ratio)} (${seg.detailText})`}</title>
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
  const { t } = useI18n();
  if (alerts.length === 0) return null;
  return (
    <div className="card">
      <div className="card-title">
        <span>{t.liveAlertsTitle(alerts.length)}</span>
        <button className="btn btn-sm" onClick={onClear}>
          {t.clear}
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

export function NoCaptureEmptyState({
  sectionTitle,
  seedingDemo,
  onSeedDemo,
  onGoCaptures,
}: {
  sectionTitle: string;
  seedingDemo: boolean;
  onSeedDemo: () => void;
  onGoCaptures: () => void;
}) {
  const { t } = useI18n();
  return (
    <>
      <div className="page-header">
        <div>
          <h1 className="page-title">{sectionTitle}</h1>
        </div>
      </div>
      <div className="card">
        <div className="empty-state">
          <h2 className="empty-state-title">{t.noCaptureTitle}</h2>
          <p className="empty-state-desc">{t.noCaptureDesc}</p>
          <div className="empty-state-actions">
            <button className="btn btn-primary" onClick={onSeedDemo} disabled={seedingDemo}>
              <Sparkles size={14} />
              {seedingDemo ? t.loadingDemo : t.loadDemoBtn}
            </button>
            <button className="btn" onClick={onGoCaptures}>
              {t.goCaptureControl}
            </button>
          </div>
        </div>
      </div>
    </>
  );
}
