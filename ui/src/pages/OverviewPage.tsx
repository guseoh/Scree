import { useNavigate, useParams } from 'react-router-dom';
import { useOverview } from '../api/queries';
import { CompletenessBadge, ErrorBanner } from '../components/common/CommonBadges';
import { categoryColor, categoryLabel, formatMs, formatNanosAsMs, formatPercent } from '../components/common/format';

export function OverviewPage() {
  const { id } = useParams();
  const navigate = useNavigate();
  const query = useOverview(id);

  if (query.isLoading) return <div className="empty-state">Loading overview...</div>;
  if (query.error) return <ErrorBanner error={query.error} />;
  const o = query.data;
  if (!o) return <div className="empty-state">Capture not found.</div>;

  const cap = encodeURIComponent(o.captureId);
  const satRatio =
    o.pool.maxPoolSize && o.pool.maxPoolSize > 0
      ? Math.round((o.pool.peakActiveLeases / o.pool.maxPoolSize) * 100)
      : null;

  return (
    <>
      <div className="page-header">
        <div>
          <h1 className="page-title">{o.label}</h1>
          <p className="page-subtitle mono">{o.captureId}</p>
        </div>
        <CompletenessBadge status={o.status} completeness={o.completeness} />
      </div>

      {(o.completeness !== 'COMPLETE' || o.warnings.length > 0) && (
        <div className="banner banner-warn">
          <span>
            <strong>Completeness Caution:</strong> {o.completeness}
            {o.warnings.length > 0 && ` — ${o.warnings.join(', ')}`}
          </span>
        </div>
      )}

      <div className="grid-kpis">
        <div className="kpi-card">
          <span className="kpi-label">Peak Active / Max Pool</span>
          <span className="kpi-value">
            {o.pool.peakActiveLeases} / {o.pool.maxPoolSize ?? '?'}
          </span>
          <span className="kpi-sub">
            {satRatio !== null ? `${satRatio}% saturated · ` : ''}
            {o.pool.observedPhysicalSessions} physical sessions
          </span>
        </div>

        <div className="kpi-card">
          <span className="kpi-label">Acquire Wait (P50 / P95 / P99)</span>
          <span className="kpi-value">{formatMs(o.kpis.acquireWaitMs.p95)}</span>
          <span className="kpi-sub">
            P50 {o.kpis.acquireWaitMs.p50.toFixed(1)} · P99 {o.kpis.acquireWaitMs.p99.toFixed(1)} · Fail{' '}
            <span style={{ color: o.kpis.failedAcquireAttempts > 0 ? 'var(--status-error)' : undefined }}>
              {o.kpis.failedAcquireAttempts}
            </span>
          </span>
        </div>

        <div className="kpi-card">
          <span className="kpi-label">Lease Duration (P50 / P95 / P99)</span>
          <span className="kpi-value">{formatMs(o.kpis.leaseDurationMs.p95)}</span>
          <span className="kpi-sub">
            P50 {o.kpis.leaseDurationMs.p50.toFixed(1)} · P99 {o.kpis.leaseDurationMs.p99.toFixed(1)} ·{' '}
            {o.kpis.totalLeases} leases
          </span>
        </div>

        <div className="kpi-card clickable" onClick={() => navigate(`/captures/${cap}/locks`)}>
          <span className="kpi-label">Lock Wait Observations</span>
          <span
            className="kpi-value"
            style={{ color: o.kpis.lockWaitObservations > 0 ? 'var(--cat-lock)' : undefined }}
          >
            {o.kpis.lockWaitObservations}
          </span>
          <span className="kpi-sub">Click to open Lock Graph →</span>
        </div>

        <div className="kpi-card clickable" onClick={() => navigate(`/captures/${cap}/sql`)}>
          <span className="kpi-label">N+1 / OSIV Suspected</span>
          <span className="kpi-value">
            {o.kpis.nPlusOneSuspectedLeases} / {o.kpis.osivExtendedLeases}
          </span>
          <span className="kpi-sub">Click to inspect SQL Hotspots →</span>
        </div>
      </div>

      <div className="card">
        <div className="card-title">
          <span>Exclusive Lease Time Attribution (100%)</span>
          <span style={{ fontSize: 11, color: 'var(--text-muted)' }}>
            No double counting; lock wait is evidence, not subtracted from SQL.
          </span>
        </div>

        <svg width="100%" height="28" role="img" aria-label="Exclusive attribution stacked bar">
          <defs>
            <pattern id="ov-hatch" width="8" height="8" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
              <rect width="8" height="8" fill="#475569" fillOpacity="0.4" />
              <line x1="0" y1="0" x2="0" y2="8" stroke="#94A3B8" strokeWidth="2" />
            </pattern>
          </defs>
          {(() => {
            let xPct = 0;
            return o.attributionBreakdown.map((b) => {
              const wPct = Math.max(0, b.ratio * 100);
              const rect = (
                <rect
                  key={b.category}
                  x={`${xPct}%`}
                  y={0}
                  width={`${wPct}%`}
                  height={28}
                  fill={b.category === 'UNKNOWN' ? 'url(#ov-hatch)' : categoryColor(b.category)}
                >
                  <title>{`${categoryLabel(b.category)}: ${formatPercent(b.ratio)} (${formatNanosAsMs(b.totalNanos)})`}</title>
                </rect>
              );
              xPct += wPct;
              return rect;
            });
          })()}
        </svg>

        <div className="table-wrap" style={{ marginTop: 12 }}>
          <table className="data-table">
            <thead>
              <tr>
                <th>Category</th>
                <th>Total Time</th>
                <th>Share</th>
              </tr>
            </thead>
            <tbody>
              {o.attributionBreakdown.map((b) => (
                <tr key={b.category}>
                  <td>
                    <span className="badge badge-muted">
                      <span
                        className="dot"
                        style={{ background: categoryColor(b.category), borderRadius: 2 }}
                      />
                      {categoryLabel(b.category)}
                    </span>
                  </td>
                  <td className="mono-num">{formatNanosAsMs(b.totalNanos)}</td>
                  <td className="mono-num">{formatPercent(b.ratio)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>

      <div className="card">
        <div className="card-title">Top Bottleneck Routes ({o.topRoutes.length})</div>
        {o.topRoutes.length === 0 ? (
          <div className="empty-state" style={{ padding: 20 }}>
            No HTTP route attribution recorded for this capture.
          </div>
        ) : (
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>Route</th>
                  <th>Requests</th>
                  <th>Avg Leases / Req</th>
                  <th>P95 Acquire Wait</th>
                  <th>P95 Lease Duration</th>
                  <th>Avg SQL / Lease</th>
                </tr>
              </thead>
              <tbody>
                {o.topRoutes.map((r) => {
                  const fullRoute = `${r.httpMethod} ${r.route}`;
                  return (
                    <tr
                      key={fullRoute}
                      className="clickable"
                      onClick={() =>
                        navigate(`/captures/${cap}/timeline?route=${encodeURIComponent(fullRoute)}`)
                      }
                    >
                      <td className="mono">{fullRoute}</td>
                      <td className="mono-num">{r.requestCount}</td>
                      <td className="mono-num">{r.avgLeasesPerRequest.toFixed(2)}</td>
                      <td className="mono-num">{formatMs(r.p95AcquireWaitMs)}</td>
                      <td className="mono-num">{formatMs(r.p95LeaseDurationMs)}</td>
                      <td className="mono-num">{r.avgSqlPerLease.toFixed(1)}</td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </>
  );
}
