import { useMemo, useState } from 'react';
import { ArrowLeftRight, FileText, Sparkles } from 'lucide-react';
import { useSearchParams } from 'react-router-dom';
import { api } from '../api/client';
import { useCaptures, useCompare } from '../api/queries';
import { AttributionBar, ErrorBanner } from '../components/common/CommonBadges';
import { formatCountDelta, formatDelta, formatMs } from '../components/common/format';
import { ExpandableSql } from '../components/common/SqlText';
import { diffLookalikeSql } from '../components/common/sqlDiff';
import { useI18n } from '../i18n';
import type { SqlDiffStatus } from '../types/scree';

function KpiDeltaCard({
  label,
  baseVal,
  targetVal,
  deltaText,
  delta,
}: {
  label: string;
  baseVal: string;
  targetVal: string;
  deltaText: string;
  delta: number;
}) {
  const color =
    delta < 0 ? 'var(--status-ok)' : delta > 0 ? 'var(--status-error)' : 'var(--text-muted)';
  return (
    <div className="kpi-card">
      <span className="kpi-label">{label}</span>
      <span className="kpi-value" style={{ fontSize: 18, color }}>
        {deltaText}
      </span>
      <span className="kpi-sub">
        {baseVal} → {targetVal}
      </span>
    </div>
  );
}

export function ComparePage({
  onSeedDemo,
  seedingDemo = false,
}: {
  onSeedDemo?: () => void;
  seedingDemo?: boolean;
}) {
  const { locale, t } = useI18n();
  const [searchParams, setSearchParams] = useSearchParams();
  const capturesQuery = useCaptures();
  const captures = capturesQuery.data ?? [];

  const hasTwoCaptures = captures.length >= 2;
  const baseId = searchParams.get('base') ?? (hasTwoCaptures ? captures[1].captureId : '');
  const targetId = searchParams.get('target') ?? (hasTwoCaptures ? captures[0].captureId : '');
  const isSelfCompare = Boolean(baseId && targetId && baseId === targetId);

  const [sqlFilter, setSqlFilter] = useState<'ALL' | SqlDiffStatus>('ALL');

  const compareQuery = useCompare(
    !isSelfCompare && baseId ? baseId : undefined,
    !isSelfCompare && targetId ? targetId : undefined,
  );
  const report = compareQuery.data;

  const updateParam = (key: 'base' | 'target', value: string) => {
    const next = new URLSearchParams(searchParams);
    next.set(key, value);
    setSearchParams(next, { replace: true });
  };

  const handleSwap = () => {
    if (!baseId || !targetId) return;
    const next = new URLSearchParams(searchParams);
    next.set('base', targetId);
    next.set('target', baseId);
    setSearchParams(next, { replace: true });
  };

  const sqlSegments = useMemo(
    () => diffLookalikeSql((report?.sqlDiffs ?? []).map((s) => s.sqlTemplate)),
    [report],
  );
  const filteredSql =
    report?.sqlDiffs.filter((s) => sqlFilter === 'ALL' || s.status === sqlFilter) ?? [];

  return (
    <>
      <div className="page-header">
        <h1 className="page-title">{locale === 'ko' ? '전후 비교' : 'Compare'}</h1>
        {report && !isSelfCompare && baseId && targetId && (
          <a
            className="btn btn-sm"
            href={api.markdownCompareUrl(baseId, targetId)}
            download
            title={locale === 'ko' ? '비교 리포트(.md) 다운로드' : 'Download comparison report (.md)'}
          >
            <FileText size={12} />
            Markdown
          </a>
        )}
      </div>

      <div className="control-bar">
        <div className="toolbar" style={{ flex: 1, minWidth: 260 }}>
          <span style={{ fontSize: 11.5, color: 'var(--text-muted)', whiteSpace: 'nowrap' }}>Before</span>
          <select
            id="cmp-base"
            className="select"
            style={{ flex: 1, minWidth: 160 }}
            aria-label={t.baseSelectLabel}
            value={baseId}
            onChange={(e) => updateParam('base', e.target.value)}
          >
            <option value="" disabled>
              {t.selectBaseOption}
            </option>
            {captures.map((c) => (
              <option key={c.captureId} value={c.captureId}>
                {c.label}
              </option>
            ))}
          </select>

          <button
            className="btn btn-ghost btn-icon"
            onClick={handleSwap}
            disabled={!baseId || !targetId}
            title={t.swapBtn}
            aria-label={t.swapBtn}
          >
            <ArrowLeftRight size={14} />
          </button>

          <span style={{ fontSize: 11.5, color: 'var(--text-muted)', whiteSpace: 'nowrap' }}>After</span>
          <select
            id="cmp-target"
            className="select"
            style={{ flex: 1, minWidth: 160 }}
            aria-label={t.targetSelectLabel}
            value={targetId}
            onChange={(e) => updateParam('target', e.target.value)}
          >
            <option value="" disabled>
              {t.selectTargetOption}
            </option>
            {captures.map((c) => (
              <option key={c.captureId} value={c.captureId}>
                {c.label}
              </option>
            ))}
          </select>
        </div>
      </div>

      {compareQuery.error && <ErrorBanner error={compareQuery.error} />}
      {captures.length < 2 && !baseId ? (
        <div className="card">
          <div className="empty-state">
            <h2 className="empty-state-title">{t.compareTitle}</h2>
            <p className="empty-state-desc">{t.needTwoCaptures}</p>
            {onSeedDemo && (
              <div className="empty-state-actions">
                <button className="btn btn-primary" onClick={onSeedDemo} disabled={seedingDemo}>
                  <Sparkles size={13} />
                  {seedingDemo ? t.loadingDemo : t.loadDemoBtn}
                </button>
              </div>
            )}
          </div>
        </div>
      ) : isSelfCompare ? (
        <div className="banner banner-warn">
          <span>{t.selfCompareWarn}</span>
        </div>
      ) : !baseId || !targetId ? (
        <div className="empty-state">{t.selfCompareWarn}</div>
      ) : compareQuery.isLoading ? (
        <div className="empty-state">{t.computingDiff}</div>
      ) : (
        report && (
          <>
            {(report.base.completeness !== 'COMPLETE' || report.target.completeness !== 'COMPLETE') && (
              <div className="banner banner-warn">
                <span>
                  <strong>{t.completenessCaution}</strong>{' '}
                  {t.compareCaution(report.base.completeness, report.target.completeness)}
                </span>
              </div>
            )}

            <div className="grid-kpis-3">
              <KpiDeltaCard
                label={t.deltaAcqWait}
                baseVal={formatMs(report.kpiDiff.p95AcquireWaitMs.base)}
                targetVal={formatMs(report.kpiDiff.p95AcquireWaitMs.target)}
                deltaText={formatDelta(report.kpiDiff.p95AcquireWaitMs.delta)}
                delta={report.kpiDiff.p95AcquireWaitMs.delta}
              />
              <KpiDeltaCard
                label={t.deltaLeaseHold}
                baseVal={formatMs(report.kpiDiff.p95LeaseDurationMs.base)}
                targetVal={formatMs(report.kpiDiff.p95LeaseDurationMs.target)}
                deltaText={formatDelta(report.kpiDiff.p95LeaseDurationMs.delta)}
                delta={report.kpiDiff.p95LeaseDurationMs.delta}
              />
              <KpiDeltaCard
                label={t.deltaFailedAcq}
                baseVal={String(report.kpiDiff.failedAcquireAttempts.base)}
                targetVal={String(report.kpiDiff.failedAcquireAttempts.target)}
                deltaText={formatCountDelta(report.kpiDiff.failedAcquireAttempts.delta)}
                delta={report.kpiDiff.failedAcquireAttempts.delta}
              />
              <KpiDeltaCard
                label={t.deltaLockObs}
                baseVal={String(report.kpiDiff.lockWaitObservations.base)}
                targetVal={String(report.kpiDiff.lockWaitObservations.target)}
                deltaText={formatCountDelta(report.kpiDiff.lockWaitObservations.delta)}
                delta={report.kpiDiff.lockWaitObservations.delta}
              />
              <KpiDeltaCard
                label={t.deltaNPlusOne}
                baseVal={String(report.kpiDiff.nPlusOneSuspectedLeases.base)}
                targetVal={String(report.kpiDiff.nPlusOneSuspectedLeases.target)}
                deltaText={formatCountDelta(report.kpiDiff.nPlusOneSuspectedLeases.delta)}
                delta={report.kpiDiff.nPlusOneSuspectedLeases.delta}
              />
              <KpiDeltaCard
                label={t.deltaNPlusOneRequests}
                baseVal={String(report.kpiDiff.nPlusOneSuspectedRequests.base)}
                targetVal={String(report.kpiDiff.nPlusOneSuspectedRequests.target)}
                deltaText={formatCountDelta(report.kpiDiff.nPlusOneSuspectedRequests.delta)}
                delta={report.kpiDiff.nPlusOneSuspectedRequests.delta}
              />
              <KpiDeltaCard
                label={t.deltaOsiv}
                baseVal={String(report.kpiDiff.osivExtendedLeases.base)}
                targetVal={String(report.kpiDiff.osivExtendedLeases.target)}
                deltaText={formatCountDelta(report.kpiDiff.osivExtendedLeases.delta)}
                delta={report.kpiDiff.osivExtendedLeases.delta}
              />
              <KpiDeltaCard
                label={t.deltaPostTxIdle}
                baseVal={String(report.kpiDiff.postTxIdleHoldLeases.base)}
                targetVal={String(report.kpiDiff.postTxIdleHoldLeases.target)}
                deltaText={formatCountDelta(report.kpiDiff.postTxIdleHoldLeases.delta)}
                delta={report.kpiDiff.postTxIdleHoldLeases.delta}
              />
              <KpiDeltaCard
                label={t.deltaConcurrentLeases}
                baseVal={String(report.kpiDiff.concurrentLeaseRequests.base)}
                targetVal={String(report.kpiDiff.concurrentLeaseRequests.target)}
                deltaText={formatCountDelta(report.kpiDiff.concurrentLeaseRequests.delta)}
                delta={report.kpiDiff.concurrentLeaseRequests.delta}
              />
              <KpiDeltaCard
                label={t.deltaExternalIoInTx}
                baseVal={String(report.kpiDiff.externalIoInTxCalls.base)}
                targetVal={String(report.kpiDiff.externalIoInTxCalls.target)}
                deltaText={formatCountDelta(report.kpiDiff.externalIoInTxCalls.delta)}
                delta={report.kpiDiff.externalIoInTxCalls.delta}
              />
              <KpiDeltaCard
                label={t.deltaRepeatedAcquire}
                baseVal={String(report.kpiDiff.repeatedAcquireRequests.base)}
                targetVal={String(report.kpiDiff.repeatedAcquireRequests.target)}
                deltaText={formatCountDelta(report.kpiDiff.repeatedAcquireRequests.delta)}
                delta={report.kpiDiff.repeatedAcquireRequests.delta}
              />
            </div>

            <div className="card">
              <div className="card-title">{t.attrCompareTitle}</div>
              <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                {(['base', 'target'] as const).map((side) => (
                  <div key={side}>
                    <div style={{ fontSize: 11.5, color: 'var(--text-secondary)', marginBottom: 4 }}>
                      {side === 'base' ? `Before · ${report.base.label}` : `After · ${report.target.label}`}
                    </div>
                    <AttributionBar
                      height={20}
                      ariaLabel={`${side} attribution stacked bar`}
                      segments={report.attributionDiff.map((a) => ({
                        category: a.category,
                        ratio: side === 'base' ? a.baseRatio : a.targetRatio,
                        detailText: formatMs(side === 'base' ? a.baseTotalMs : a.targetTotalMs),
                      }))}
                    />
                  </div>
                ))}
              </div>
            </div>

            <div className="card">
              <div className="card-title">{t.routeDiffTitle}</div>
              {report.routeDiffs.length === 0 ? (
                <div className="empty-state" style={{ padding: 20 }}>
                  {t.noRouteDiff}
                </div>
              ) : (
                <div className="table-wrap">
                  <table className="data-table">
                    <thead>
                      <tr>
                        <th>{t.colRoute}</th>
                        <th>{t.colP95LeaseDiff}</th>
                        <th>{t.colAvgSqlReqDiff}</th>
                        <th>{t.colAvgSqlDiff}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {report.routeDiffs.map((r) => (
                        <tr key={r.routeKey}>
                          <td className="mono">{r.routeKey}</td>
                          <td className="mono-num">
                            {formatMs(r.baseP95LeaseMs)} → {formatMs(r.targetP95LeaseMs)}
                          </td>
                          <td className="mono-num">
                            {r.baseAvgSqlPerRequest.toFixed(1)} → {r.targetAvgSqlPerRequest.toFixed(1)}
                          </td>
                          <td className="mono-num">
                            {r.baseAvgSqlPerLease.toFixed(1)} → {r.targetAvgSqlPerLease.toFixed(1)}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </div>

            <div className="card">
              <div className="card-title">
                <span>{t.sqlDiffTitle(filteredSql.length)}</span>
                <select
                  className="select select-compact"
                  aria-label="Filter SQL diffs by status"
                  value={sqlFilter}
                  onChange={(e) => setSqlFilter(e.target.value as 'ALL' | SqlDiffStatus)}
                >
                  <option value="ALL">{t.allStatuses}</option>
                  <option value="IMPROVED">IMPROVED</option>
                  <option value="REGRESSED">REGRESSED</option>
                  <option value="REMOVED_IN_TARGET">REMOVED_IN_TARGET</option>
                  <option value="NEW_IN_TARGET">NEW_IN_TARGET</option>
                  <option value="UNCHANGED">UNCHANGED</option>
                </select>
              </div>
              {filteredSql.length === 0 ? (
                <div className="empty-state" style={{ padding: 20 }}>
                  {t.noSqlDiffMatch}
                </div>
              ) : (
                <div className="table-wrap">
                  <table className="data-table">
                    <thead>
                      <tr>
                        <th>{t.colStatus}</th>
                        <th>{t.colTemplate}</th>
                        <th>{locale === 'ko' ? '실행당 평균' : 'Mean per execution'}</th>
                        <th>{locale === 'ko' ? '전체 요청당 횟수' : 'Calls per HTTP request'}</th>
                        <th>{t.colCountDiff}</th>
                        <th>{t.colTimeDiff}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {filteredSql.map((s) => {
                        const badge =
                          s.status === 'IMPROVED' || s.status === 'REMOVED_IN_TARGET'
                            ? 'badge-ok'
                            : s.status === 'REGRESSED' || s.status === 'NEW_IN_TARGET'
                              ? 'badge-error'
                              : 'badge-muted';
                        return (
                          <tr key={s.sqlFingerprint}>
                            <td>
                              <span className={`badge ${badge}`}>{s.status}</span>
                            </td>
                            <td>
                              <ExpandableSql
                                sql={s.sqlTemplate ?? s.sqlFingerprint}
                                segments={sqlSegments.get(s.sqlTemplate ?? '')}
                              />
                            </td>
                            <td className="mono-num">
                              {s.baseAvgMs == null ? '—' : formatMs(s.baseAvgMs)} → {s.targetAvgMs == null ? '—' : formatMs(s.targetAvgMs)}
                            </td>
                            <td className="mono-num">
                              {s.baseCallsPerRequest?.toFixed(3) ?? '—'} → {s.targetCallsPerRequest?.toFixed(3) ?? '—'}
                            </td>
                            <td className="mono-num">
                              {s.baseCount} → {s.targetCount}
                            </td>
                            <td className="mono-num">
                              {formatMs(s.baseTotalMs)} → {formatMs(s.targetTotalMs)}
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              )}
            </div>
          </>
        )
      )}
    </>
  );
}
