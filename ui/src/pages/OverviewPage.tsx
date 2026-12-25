import { ArrowRight, CheckCircle2, AlertTriangle } from 'lucide-react';
import { useNavigate, useParams } from 'react-router-dom';
import { useOverview } from '../api/queries';
import { AttributionBar, CompletenessBadge, ErrorBanner } from '../components/common/CommonBadges';
import { categoryColor, formatMs, formatNanosAsMs, formatPercent } from '../components/common/format';
import { useI18n } from '../i18n';

export function OverviewPage() {
  const { t, catLabel } = useI18n();
  const { id } = useParams();
  const navigate = useNavigate();
  const query = useOverview(id);

  if (query.isLoading) return <div className="empty-state">{t.loading}</div>;
  if (query.error) return <ErrorBanner error={query.error} />;
  const o = query.data;
  if (!o) return <div className="empty-state">{t.noCaptureTitle}</div>;

  const cap = encodeURIComponent(o.captureId);
  const satRatio =
    o.pool.maxPoolSize && o.pool.maxPoolSize > 0
      ? Math.round((o.pool.peakActiveLeases / o.pool.maxPoolSize) * 100)
      : null;

  const residualEntry = o.attributionBreakdown.find((b) => b.category === 'NON_JDBC_RESIDUAL');
  const residualRatio = residualEntry?.ratio ?? 0;

  const insights: Array<{ tone: 'error' | 'warn' | 'ok'; text: string; actionPath?: string; actionLabel?: string }> = [];
  if (o.kpis.lockWaitObservations > 0) {
    insights.push({
      tone: 'error',
      text: t.insightLock(o.kpis.lockWaitObservations),
      actionPath: `/captures/${cap}/locks`,
      actionLabel: t.navLocks,
    });
  }
  if (o.kpis.nPlusOneSuspectedLeases > 0) {
    insights.push({
      tone: 'warn',
      text: t.insightNPlusOne(o.kpis.nPlusOneSuspectedLeases),
      actionPath: `/captures/${cap}/sql`,
      actionLabel: t.navSql,
    });
  }
  if (o.kpis.osivExtendedLeases > 0) {
    insights.push({
      tone: 'warn',
      text: t.insightOsiv(o.kpis.osivExtendedLeases),
      actionPath: `/captures/${cap}/timeline?onlyContended=true`,
      actionLabel: t.navTimeline,
    });
  }
  if (residualRatio >= 0.25) {
    insights.push({
      tone: 'warn',
      text: t.insightResidual(formatPercent(residualRatio)),
      actionPath: `/captures/${cap}/timeline`,
      actionLabel: t.navTimeline,
    });
  }
  if (insights.length === 0) {
    insights.push({ tone: 'ok', text: t.insightHealthy });
  }

  return (
    <>
      <div className="page-header">
        <div>
          <h1 className="page-title">{o.label}</h1>
          <p className="page-subtitle">
            <span className="mono">{o.captureId}</span> · {t.overviewSubtitle}
          </p>
        </div>
        <CompletenessBadge status={o.status} completeness={o.completeness} />
      </div>

      {(o.completeness !== 'COMPLETE' || o.warnings.length > 0) && (
        <div className="banner banner-warn">
          <span>
            <strong>{t.completenessCaution}</strong> {o.completeness}
            {o.warnings.length > 0 && ` — ${o.warnings.join(', ')}`}
          </span>
        </div>
      )}

      <div className="grid-kpis">
        <div className="kpi-card">
          <span className="kpi-label">{t.kpiPeakPool}</span>
          <span className="kpi-value">
            {o.pool.peakActiveLeases} / {o.pool.maxPoolSize ?? '?'}
          </span>
          <span className="kpi-sub">
            {satRatio !== null
              ? t.kpiSaturated(satRatio, o.pool.observedPhysicalSessions)
              : t.kpiPhysicalOnly(o.pool.observedPhysicalSessions)}
          </span>
        </div>

        <div className="kpi-card">
          <span className="kpi-label">{t.kpiAcquireWait}</span>
          <span className="kpi-value">{formatMs(o.kpis.acquireWaitMs.p95)}</span>
          <span className="kpi-sub">
            P50 {o.kpis.acquireWaitMs.p50.toFixed(1)} · P99 {o.kpis.acquireWaitMs.p99.toFixed(1)} ·{' '}
            {t.kpiFailLabel}{' '}
            <span style={{ color: o.kpis.failedAcquireAttempts > 0 ? 'var(--status-error)' : undefined }}>
              {o.kpis.failedAcquireAttempts}
            </span>
          </span>
        </div>

        <div className="kpi-card">
          <span className="kpi-label">{t.kpiLeaseDuration}</span>
          <span className="kpi-value">{formatMs(o.kpis.leaseDurationMs.p95)}</span>
          <span className="kpi-sub">
            P50 {o.kpis.leaseDurationMs.p50.toFixed(1)} · P99 {o.kpis.leaseDurationMs.p99.toFixed(1)} ·{' '}
            {t.kpiLeasesUnit(o.kpis.totalLeases)}
          </span>
        </div>

        <div
          className="kpi-card clickable"
          role="button"
          tabIndex={0}
          onClick={() => navigate(`/captures/${cap}/locks`)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' || e.key === ' ') {
              e.preventDefault();
              navigate(`/captures/${cap}/locks`);
            }
          }}
        >
          <span className="kpi-label">{t.kpiLockWaits}</span>
          <span
            className="kpi-value"
            style={{ color: o.kpis.lockWaitObservations > 0 ? 'var(--cat-lock)' : undefined }}
          >
            {o.kpis.lockWaitObservations}
          </span>
          <span className="kpi-sub" style={{ color: 'var(--accent-primary)' }}>
            {t.kpiOpenLocks}
          </span>
        </div>

        <div
          className="kpi-card clickable"
          role="button"
          tabIndex={0}
          onClick={() => navigate(`/captures/${cap}/sql`)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' || e.key === ' ') {
              e.preventDefault();
              navigate(`/captures/${cap}/sql`);
            }
          }}
        >
          <span className="kpi-label">{t.kpiNPlusOneOsiv}</span>
          <span className="kpi-value">
            {o.kpis.nPlusOneSuspectedLeases} / {o.kpis.osivExtendedLeases}
          </span>
          <span className="kpi-sub" style={{ color: 'var(--accent-primary)' }}>
            {t.kpiOpenSql}
          </span>
        </div>
      </div>

      <div className="card">
        <div className="card-title">{t.insightTitle}</div>
        <div className="insight-list">
          {insights.map((ins, idx) => (
            <div key={idx} className={`insight-item ${ins.tone}`}>
              <span style={{ display: 'inline-flex', alignItems: 'center', gap: 8 }}>
                {ins.tone === 'ok' ? (
                  <CheckCircle2 size={15} style={{ color: 'var(--status-ok)', flexShrink: 0 }} />
                ) : (
                  <AlertTriangle
                    size={15}
                    style={{
                      color: ins.tone === 'error' ? 'var(--status-error)' : 'var(--status-warn)',
                      flexShrink: 0,
                    }}
                  />
                )}
                <span>{ins.text}</span>
              </span>
              {ins.actionPath && ins.actionLabel && (
                <button className="btn btn-sm" onClick={() => navigate(ins.actionPath!)}>
                  {ins.actionLabel} <ArrowRight size={12} />
                </button>
              )}
            </div>
          ))}
        </div>
      </div>

      <div className="card">
        <div className="card-title">
          <span>{t.attributionTitle}</span>
          <span style={{ fontSize: 11.5, fontWeight: 400, color: 'var(--text-muted)' }}>
            {t.attributionNote}
          </span>
        </div>

        <AttributionBar
          segments={o.attributionBreakdown.map((b) => ({
            category: b.category,
            ratio: b.ratio,
            detailText: formatNanosAsMs(b.totalNanos),
          }))}
          height={28}
          ariaLabel={t.attributionTitle}
        />

        <div className="table-wrap" style={{ marginTop: 12 }}>
          <table className="data-table">
            <thead>
              <tr>
                <th>{t.colCategory}</th>
                <th>{t.colTotalTime}</th>
                <th>{t.colShare}</th>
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
                      {catLabel(b.category)}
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
        <div className="card-title">{t.topRoutesTitle(o.topRoutes.length)}</div>
        {o.topRoutes.length === 0 ? (
          <div className="empty-state" style={{ padding: 20 }}>
            {t.noRoutesMsg}
          </div>
        ) : (
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>{t.colRoute}</th>
                  <th>{t.colRequests}</th>
                  <th>{t.colAvgLeasesReq}</th>
                  <th>{t.colP95Wait}</th>
                  <th>{t.colP95Hold}</th>
                  <th>{t.colAvgSqlLease}</th>
                </tr>
              </thead>
              <tbody>
                {o.topRoutes.map((r) => {
                  const fullRoute = `${r.httpMethod} ${r.route}`;
                  return (
                    <tr
                      key={fullRoute}
                      className="clickable"
                      tabIndex={0}
                      onClick={() =>
                        navigate(`/captures/${cap}/timeline?route=${encodeURIComponent(fullRoute)}`)
                      }
                      onKeyDown={(e) => {
                        if (e.key === 'Enter' || e.key === ' ') {
                          e.preventDefault();
                          navigate(`/captures/${cap}/timeline?route=${encodeURIComponent(fullRoute)}`);
                        }
                      }}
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
