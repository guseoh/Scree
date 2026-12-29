import { AlertTriangle, ArrowUpRight, CheckCircle2, FileText } from 'lucide-react';
import { useQuery } from '@tanstack/react-query';
import { useNavigate, useParams } from 'react-router-dom';
import { api } from '../api/client';
import { useOverview } from '../api/queries';
import { AttributionBar, CompletenessBadge, ErrorBanner } from '../components/common/CommonBadges';
import { categoryColor, formatMs, formatNanosAsMs, formatPercent } from '../components/common/format';
import { useI18n } from '../i18n';
import type { ConnectionWarning, ConnectionWarningType } from '../types/scree';

export function OverviewPage({ onSelectLease }: { onSelectLease: (leaseId: number) => void }) {
  const { locale, t, catLabel } = useI18n();
  const { id } = useParams();
  const navigate = useNavigate();
  const query = useOverview(id);
  const pools = useQuery({
    queryKey: ['pool-waits', id],
    queryFn: ({ signal }) => api.poolWaits(id!, signal),
    enabled: !!id && query.data?.status === 'COMPLETED',
  });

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

  // One request can repeat a query across many short leases, so the request count is the primary signal.
  const nPlusOneSignals = Math.max(o.kpis.nPlusOneSuspectedRequests, o.kpis.nPlusOneSuspectedLeases);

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
  if (nPlusOneSignals > 0) {
    anomalies.push({
      tone: 'warn',
      label:
        locale === 'ko'
          ? `N+1 의심 요청 ${o.kpis.nPlusOneSuspectedRequests}건 · Lease ${o.kpis.nPlusOneSuspectedLeases}개`
          : `N+1 in ${o.kpis.nPlusOneSuspectedRequests} requests · ${o.kpis.nPlusOneSuspectedLeases} leases`,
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
  if (o.kpis.postTxIdleHoldLeases > 0) {
    anomalies.push({
      tone: 'warn',
      label:
        locale === 'ko'
          ? `커밋 후 유휴 점유 ${o.kpis.postTxIdleHoldLeases}건`
          : `${o.kpis.postTxIdleHoldLeases} idle holds after commit`,
      path: `/captures/${cap}/timeline?onlyContended=true`,
    });
  }
  const usageCounts: Array<[ConnectionWarningType, number]> = [
    ['CONCURRENT_LEASES', o.kpis.concurrentLeaseRequests],
    ['EXTERNAL_IO_IN_TX', o.kpis.externalIoInTxCalls],
    ['REPEATED_ACQUIRE', o.kpis.repeatedAcquireRequests],
  ];
  for (const [type, count] of usageCounts) {
    if (count === 0) continue;
    const route = o.connectionWarnings.find((w) => w.type === type)?.route;
    anomalies.push({
      tone: 'warn',
      label: `${t.connWarning[type].label} ${count}${locale === 'ko' ? '건' : ''}`,
      path: `/captures/${cap}/timeline${route ? `?route=${encodeURIComponent(route)}` : ''}`,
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
    o.kpis.lockWaitObservations + nPlusOneSignals + o.kpis.osivExtendedLeases;
  const describeWarning = (raw: string) => {
    const [code, count = ''] = raw.split(':');
    return t.captureWarning[code]?.(count) ?? raw;
  };
  const describeUsage = (w: ConnectionWarning) => {
    if (w.type === 'EXTERNAL_IO_IN_TX') {
      return t.connWarning.EXTERNAL_IO_IN_TX.detail(w.target ?? '—', w.callCount, formatMs(w.totalCallMs));
    }
    return w.type === 'CONCURRENT_LEASES'
      ? t.connWarning.CONCURRENT_LEASES.detail(w.maxPerRequest, o.pool.maxPoolSize)
      : t.connWarning.REPEATED_ACQUIRE.detail(w.maxPerRequest);
  };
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
            {o.warnings.length > 0 && ` — ${o.warnings.map(describeWarning).join(' · ')}`}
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
            {o.kpis.lockWaitObservations} · {nPlusOneSignals} · {o.kpis.osivExtendedLeases}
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

      {o.connectionWarnings.length > 0 && (
        <div className="card">
          <div className="card-title">{t.connWarningsTitle(o.connectionWarnings.length)}</div>
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>{t.colPattern}</th>
                  <th>{t.colRoute}</th>
                  <th>{t.colRequests}</th>
                  <th>{t.colWarningDetail}</th>
                  <th>{t.colSample}</th>
                </tr>
              </thead>
              <tbody>
                {o.connectionWarnings.map((w) => (
                  <tr key={`${w.type}-${w.route}-${w.target}`}>
                    <td>
                      <span className="badge badge-warn" title={t.connWarning[w.type].hint}>
                        {t.connWarning[w.type].label}
                      </span>
                    </td>
                    <td className="mono">{w.route ?? '—'}</td>
                    <td className="mono-num">{w.requestCount}</td>
                    <td>{describeUsage(w)}</td>
                    <td>
                      {w.sampleLeaseId !== null && (
                        <button className="link-btn" onClick={() => onSelectLease(w.sampleLeaseId!)}>
                          Lease #{w.sampleLeaseId}
                        </button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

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

      {pools.error && <ErrorBanner error={pools.error} />}
      {query.data?.status === 'COMPLETED' && pools.data?.map((p) => (
        <section className="card" key={p.name ?? ''}>
          <div className="card-title">
            {p.name ?? '—'} · Peak {p.peak}/{p.capacity ?? '?'}
            {p.capacity && p.capacity > 0 ? ' (' + Math.round(100 * p.peak / p.capacity) + '%)' : ''}
            {' · '}P95 {p.waits.length ? formatMs(p.p95Ms) : '—'} · {locale === 'ko' ? '실패' : 'Failures'} {p.failures}
          </div>
          <p>{locale === 'ko' ? '실패 우선 상위 10건 · 같은 풀에서 겹친 점유자 최대 10명 (인과 미확정)'
            : 'Top 10 attempts, failures first · Up to 10 overlapping holders in this pool. Causality unknown.'}</p>
          {p.waits.map((w) => (
            <details key={w.attemptId}>
              <summary style={{ cursor: 'pointer', padding: '6px 0' }}>
                #{w.attemptId} {w.route ?? '—'} · {w.failed ? 'FAIL · ' : ''}{formatMs(w.ms)}
              </summary>
              {!w.holders.length && (locale === 'ko' ? '관측된 점유자 없음' : 'No observed holders')}
              {w.holders.map((h) => (
                <div key={h.leaseId}>
                  <button className="link-btn" onClick={() => onSelectLease(h.leaseId)}>Lease #{h.leaseId}</button>
                  {' '}{h.route ?? '—'} · {formatMs(h.overlapMs)}
                  {h.sameRequest && (locale === 'ko' ? ' · 동일 요청' : ' · same request')}
                </div>
              ))}
            </details>
          ))}
        </section>
      ))}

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
                  <th>{t.colAvgSqlRequest}</th>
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
                      <td className="mono-num">{r.avgSqlPerRequest.toFixed(1)}</td>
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
