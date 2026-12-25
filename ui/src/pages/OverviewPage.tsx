import { AlertTriangle, ArrowUpRight, CheckCircle2, FileText } from 'lucide-react';
import { useNavigate, useParams } from 'react-router-dom';
import { api } from '../api/client';
import { useOverview } from '../api/queries';
import { AttributionBar, CompletenessBadge, ErrorBanner } from '../components/common/CommonBadges';
import { categoryColor, formatMs, formatNanosAsMs, formatPercent } from '../components/common/format';
import { useI18n } from '../i18n';

export function OverviewPage() {
  const { locale, t, catLabel } = useI18n();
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
  const extIoEntry = o.attributionBreakdown.find((b) => b.category === 'EXTERNAL_IO_OBSERVED');
  const extIoRatio = extIoEntry?.ratio ?? 0;

  const anomalies: Array<{ tone: 'error' | 'warn'; label: string; path: string }> = [];
  if (extIoRatio >= 0.1) {
    anomalies.push({
      tone: 'warn',
      label:
        locale === 'ko'
          ? `외부 HTTP I/O ${formatPercent(extIoRatio)}`
          : `External HTTP I/O ${formatPercent(extIoRatio)}`,
      path: `/captures/${cap}/timeline`,
    });
  }
  if (o.kpis.lockWaitObservations > 0) {
    anomalies.push({
      tone: 'error',
      label:
        locale === 'ko'
          ? `락 대기 ${o.kpis.lockWaitObservations}건`
          : `${o.kpis.lockWaitObservations} lock waits`,
      path: `/captures/${cap}/locks`,
    });
  }
  if (o.kpis.nPlusOneSuspectedLeases > 0) {
    anomalies.push({
      tone: 'warn',
      label:
        locale === 'ko'
          ? `N+1 의심 ${o.kpis.nPlusOneSuspectedLeases}건`
          : `${o.kpis.nPlusOneSuspectedLeases} N+1 leases`,
      path: `/captures/${cap}/sql`,
    });
  }
  if (o.kpis.osivExtendedLeases > 0) {
    anomalies.push({
      tone: 'warn',
      label:
        locale === 'ko'
          ? `OSIV 연장 ${o.kpis.osivExtendedLeases}건`
          : `${o.kpis.osivExtendedLeases} OSIV leases`,
      path: `/captures/${cap}/timeline?onlyContended=true`,
    });
  }
  if (residualRatio >= 0.25) {
    anomalies.push({
      tone: 'warn',
      label:
        locale === 'ko'
          ? `비-JDBC 잔여 ${formatPercent(residualRatio)}`
          : `Non-JDBC residual ${formatPercent(residualRatio)}`,
      path: `/captures/${cap}/timeline`,
    });
  }

  const totalSignals =
    o.kpis.lockWaitObservations + o.kpis.nPlusOneSuspectedLeases + o.kpis.osivExtendedLeases;
  const nonZeroBreakdown = o.attributionBreakdown.filter((b) => b.totalNanos > 0);
  const displayBreakdown = nonZeroBreakdown.length > 0 ? nonZeroBreakdown : o.attributionBreakdown;

  return (
    <>
      <div className="page-header">
        <div>
          <h1 className="page-title">{o.label}</h1>
          <div className="page-meta mono">
            <span>{o.captureId}</span>
            {o.pool.poolName && <span>· {o.pool.poolName}</span>}
            <span>· {t.kpiLeasesUnit(o.kpis.totalLeases)}</span>
            <span>· {t.kpiPhysicalOnly(o.pool.observedPhysicalSessions)}</span>
          </div>
        </div>
        <div className="toolbar">
          {anomalies.length === 0 && (
            <span className="badge badge-ok">
              <CheckCircle2 size={11} />
              {locale === 'ko' ? '병목 징후 없음' : 'Healthy'}
            </span>
          )}
          <CompletenessBadge status={o.status} completeness={o.completeness} />
          <a
            className="btn btn-sm"
            href={api.markdownReportUrl(o.captureId)}
            download
            title={locale === 'ko' ? 'Markdown 분석 리포트(.md) 다운로드' : 'Download Markdown report (.md)'}
          >
            <FileText size={12} />
            Markdown
          </a>
        </div>
      </div>

      {(o.completeness !== 'COMPLETE' || o.warnings.length > 0) && (
        <div className="banner banner-warn">
          <span>
            <strong>{t.completenessCaution}</strong> {o.completeness}
            {o.warnings.length > 0 && ` — ${o.warnings.join(', ')}`}
          </span>
        </div>
      )}

      {anomalies.length > 0 && (
        <div className="anomaly-strip">
          {anomalies.map((item) => (
            <button
              key={item.label}
              type="button"
              className={`anomaly-chip ${item.tone}`}
              onClick={() => navigate(item.path)}
            >
              <AlertTriangle
                size={13}
                style={{ color: item.tone === 'error' ? 'var(--status-error)' : 'var(--status-warn)' }}
              />
              <span>{item.label}</span>
              <ArrowUpRight size={12} style={{ color: 'var(--text-muted)' }} />
            </button>
          ))}
        </div>
      )}

      <div className="grid-kpis-4">
        <div className="kpi-card">
          <span className="kpi-label">{t.kpiPeakPool}</span>
          <span className="kpi-value">
            {o.pool.peakActiveLeases} / {o.pool.maxPoolSize ?? '?'}
          </span>
          <span className="kpi-sub">
            {satRatio !== null ? `${satRatio}%` : '—'} · {o.pool.observedPhysicalSessions}{' '}
            {locale === 'ko' ? '세션' : 'sessions'}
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
            P50 {o.kpis.leaseDurationMs.p50.toFixed(1)} · P99 {o.kpis.leaseDurationMs.p99.toFixed(1)}
          </span>
        </div>

        <div
          className="kpi-card clickable"
          role="button"
          tabIndex={0}
          onClick={() =>
            navigate(
              o.kpis.lockWaitObservations > 0 ? `/captures/${cap}/locks` : `/captures/${cap}/sql`,
            )
          }
          onKeyDown={(e) => {
            if (e.key === 'Enter' || e.key === ' ') {
              e.preventDefault();
              navigate(
                o.kpis.lockWaitObservations > 0 ? `/captures/${cap}/locks` : `/captures/${cap}/sql`,
              );
            }
          }}
        >
          <span className="kpi-label">{locale === 'ko' ? '감지된 병목 (락 · N+1 · OSIV)' : 'Signals (Lock · N+1 · OSIV)'}</span>
          <span
            className="kpi-value"
            style={{ color: totalSignals > 0 ? 'var(--cat-lock)' : 'var(--status-ok)' }}
          >
            {o.kpis.lockWaitObservations} · {o.kpis.nPlusOneSuspectedLeases} · {o.kpis.osivExtendedLeases}
          </span>
          <span className="kpi-sub">
            {totalSignals > 0
              ? locale === 'ko'
                ? '클릭하여 상세 보기 →'
                : 'Inspect details →'
              : locale === 'ko'
                ? '정상'
                : 'Clean'}
          </span>
        </div>
      </div>

      <div className="card">
        <div className="card-title">
          <span>{t.attributionTitle}</span>
        </div>

        <AttributionBar
          segments={o.attributionBreakdown.map((b) => ({
            category: b.category,
            ratio: b.ratio,
            detailText: formatNanosAsMs(b.totalNanos),
          }))}
          height={22}
          ariaLabel={t.attributionTitle}
        />

        <div className="attr-legend">
          {displayBreakdown.map((b) => (
            <span key={b.category} className="attr-legend-item">
              <span
                className="dot"
                style={{ background: categoryColor(b.category), borderRadius: 2 }}
              />
              <span>{catLabel(b.category)}</span>
              <strong className="mono-num" style={{ color: 'var(--text-primary)' }}>
                {formatPercent(b.ratio)}
              </strong>
              <span className="mono-num" style={{ color: 'var(--text-muted)', fontSize: 11 }}>
                ({formatNanosAsMs(b.totalNanos)})
              </span>
            </span>
          ))}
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
