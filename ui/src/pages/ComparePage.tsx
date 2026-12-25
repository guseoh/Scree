import { useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useCaptures, useCompare } from '../api/queries';
import { AttributionBar, ErrorBanner } from '../components/common/CommonBadges';
import { formatCountDelta, formatDelta, formatMs } from '../components/common/format';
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

export function ComparePage() {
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

  const filteredSql =
    report?.sqlDiffs.filter((s) => sqlFilter === 'ALL' || s.status === sqlFilter) ?? [];

  return (
    <>
      <div className="page-header">
        <div>
          <h1 className="page-title">Before-After Compare</h1>
          <p className="page-subtitle">
            Quantitative diff across pool contention, exclusive attribution, routes, and SQL fingerprints.
          </p>
        </div>
      </div>

      <div className="card">
        <div className="form-grid" style={{ gridTemplateColumns: '1fr 1fr' }}>
          <div className="field">
            <label htmlFor="cmp-base">Base (Before)</label>
            <select
              id="cmp-base"
              className="select"
              value={baseId}
              onChange={(e) => updateParam('base', e.target.value)}
            >
              <option value="" disabled>
                Select base capture...
              </option>
              {captures.map((c) => (
                <option key={c.captureId} value={c.captureId}>
                  {c.label} ({c.captureId.slice(0, 15)}) [{c.completeness}]
                </option>
              ))}
            </select>
          </div>
          <div className="field">
            <label htmlFor="cmp-target">Target (After)</label>
            <select
              id="cmp-target"
              className="select"
              value={targetId}
              onChange={(e) => updateParam('target', e.target.value)}
            >
              <option value="" disabled>
                Select target capture...
              </option>
              {captures.map((c) => (
                <option key={c.captureId} value={c.captureId}>
                  {c.label} ({c.captureId.slice(0, 15)}) [{c.completeness}]
                </option>
              ))}
            </select>
          </div>
        </div>
      </div>

      {compareQuery.error && <ErrorBanner error={compareQuery.error} />}
      {captures.length < 2 && !baseId ? (
        <div className="empty-state">
          At least two captures are required for comparison. Run another capture to compare before vs after.
        </div>
      ) : isSelfCompare ? (
        <div className="banner banner-warn">
          <span>Please select two different captures for Base and Target.</span>
        </div>
      ) : !baseId || !targetId ? (
        <div className="empty-state">Select two captures to compare.</div>
      ) : compareQuery.isLoading ? (
        <div className="empty-state">Computing comparison diff...</div>
      ) : (
        report && (
          <>
            {(report.base.completeness !== 'COMPLETE' || report.target.completeness !== 'COMPLETE') && (
              <div className="banner banner-warn">
                <span>
                  <strong>Completeness Caution:</strong> Base is {report.base.completeness}, Target is{' '}
                  {report.target.completeness}. Compare metrics cautiously when either run is incomplete.
                </span>
              </div>
            )}

            <div className="grid-kpis">
              <KpiDeltaCard
                label="P95 Acquire Wait"
                baseVal={formatMs(report.kpiDiff.p95AcquireWaitMs.base)}
                targetVal={formatMs(report.kpiDiff.p95AcquireWaitMs.target)}
                deltaText={formatDelta(report.kpiDiff.p95AcquireWaitMs.delta)}
                delta={report.kpiDiff.p95AcquireWaitMs.delta}
              />
              <KpiDeltaCard
                label="P95 Lease Duration"
                baseVal={formatMs(report.kpiDiff.p95LeaseDurationMs.base)}
                targetVal={formatMs(report.kpiDiff.p95LeaseDurationMs.target)}
                deltaText={formatDelta(report.kpiDiff.p95LeaseDurationMs.delta)}
                delta={report.kpiDiff.p95LeaseDurationMs.delta}
              />
              <KpiDeltaCard
                label="Failed Acquires"
                baseVal={String(report.kpiDiff.failedAcquireAttempts.base)}
                targetVal={String(report.kpiDiff.failedAcquireAttempts.target)}
                deltaText={formatCountDelta(report.kpiDiff.failedAcquireAttempts.delta)}
                delta={report.kpiDiff.failedAcquireAttempts.delta}
              />
              <KpiDeltaCard
                label="Lock Observations"
                baseVal={String(report.kpiDiff.lockWaitObservations.base)}
                targetVal={String(report.kpiDiff.lockWaitObservations.target)}
                deltaText={formatCountDelta(report.kpiDiff.lockWaitObservations.delta)}
                delta={report.kpiDiff.lockWaitObservations.delta}
              />
              <KpiDeltaCard
                label="N+1 Leases"
                baseVal={String(report.kpiDiff.nPlusOneSuspectedLeases.base)}
                targetVal={String(report.kpiDiff.nPlusOneSuspectedLeases.target)}
                deltaText={formatCountDelta(report.kpiDiff.nPlusOneSuspectedLeases.delta)}
                delta={report.kpiDiff.nPlusOneSuspectedLeases.delta}
              />
              <KpiDeltaCard
                label="OSIV Leases"
                baseVal={String(report.kpiDiff.osivExtendedLeases.base)}
                targetVal={String(report.kpiDiff.osivExtendedLeases.target)}
                deltaText={formatCountDelta(report.kpiDiff.osivExtendedLeases.delta)}
                delta={report.kpiDiff.osivExtendedLeases.delta}
              />
            </div>

            <div className="card">
              <div className="card-title">Attribution Breakdown Comparison</div>
              <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                {(['base', 'target'] as const).map((side) => (
                  <div key={side}>
                    <div style={{ fontSize: 11, color: 'var(--text-muted)', marginBottom: 4 }}>
                      {side === 'base' ? `Base: ${report.base.label}` : `Target: ${report.target.label}`}
                    </div>
                    <AttributionBar
                      height={22}
                      ariaLabel={`${side === 'base' ? 'Base' : 'Target'} attribution stacked bar`}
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
              <div className="card-title">Route Diff</div>
              {report.routeDiffs.length === 0 ? (
                <div className="empty-state" style={{ padding: 20 }}>
                  No HTTP routes recorded across either capture.
                </div>
              ) : (
                <div className="table-wrap">
                  <table className="data-table">
                    <thead>
                      <tr>
                        <th>Route</th>
                        <th>P95 Lease (Base → Target)</th>
                        <th>Avg SQL / Lease (Base → Target)</th>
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
                <span>SQL Fingerprint Diff ({filteredSql.length})</span>
                <select
                  className="select"
                  aria-label="Filter SQL diffs by status"
                  value={sqlFilter}
                  onChange={(e) => setSqlFilter(e.target.value as 'ALL' | SqlDiffStatus)}
                >
                  <option value="ALL">All Statuses</option>
                  <option value="IMPROVED">IMPROVED</option>
                  <option value="REGRESSED">REGRESSED</option>
                  <option value="REMOVED_IN_TARGET">REMOVED_IN_TARGET</option>
                  <option value="NEW_IN_TARGET">NEW_IN_TARGET</option>
                  <option value="UNCHANGED">UNCHANGED</option>
                </select>
              </div>
              {filteredSql.length === 0 ? (
                <div className="empty-state" style={{ padding: 20 }}>
                  No SQL fingerprint diffs match the selected status filter.
                </div>
              ) : (
                <div className="table-wrap">
                  <table className="data-table">
                    <thead>
                      <tr>
                        <th>Status</th>
                        <th>SQL Template</th>
                        <th>Count (Base → Target)</th>
                        <th>Total Time (Base → Target)</th>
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
                              <code className="sql-code">{s.sqlTemplate ?? s.sqlFingerprint}</code>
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
