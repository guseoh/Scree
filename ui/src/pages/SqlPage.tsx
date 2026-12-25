import { Fragment, useMemo, useState } from 'react';
import { ChevronDown, ChevronRight } from 'lucide-react';
import { useParams } from 'react-router-dom';
import { useSqlHotspots } from '../api/queries';
import { ErrorBanner } from '../components/common/CommonBadges';
import { formatMs } from '../components/common/format';

export function SqlPage({ onSelectLease }: { onSelectLease: (leaseId: number) => void }) {
  const { id } = useParams();
  const [tab, setTab] = useState<'all' | 'nplus1'>('all');
  const [sortBy, setSortBy] = useState('totalTime');
  const [thresholdDraft, setThresholdDraft] = useState('5');
  const [threshold, setThreshold] = useState(5);
  const [expanded, setExpanded] = useState<string | null>(null);

  const query = useSqlHotspots(id, sortBy, threshold);

  const rows = useMemo(() => {
    const all = query.data?.hotspots ?? [];
    return tab === 'nplus1' ? all.filter((h) => h.nPlusOneSuspectedLeases > 0) : all;
  }, [query.data, tab]);

  const maxTotalMs = useMemo(() => Math.max(...rows.map((r) => r.totalDurationMs), 1), [rows]);

  const commitThreshold = (raw: string) => {
    const parsed = Number.parseInt(raw, 10);
    if (!Number.isFinite(parsed)) {
      setThresholdDraft(String(threshold));
      return;
    }
    const clamped = Math.min(100, Math.max(2, parsed));
    setThreshold(clamped);
    setThresholdDraft(String(clamped));
  };

  if (query.isLoading && !query.data) return <div className="empty-state">Loading SQL hotspots...</div>;
  if (query.error) return <ErrorBanner error={query.error} />;

  return (
    <>
      <div className="page-header">
        <div>
          <h1 className="page-title">SQL Hotspots & N+1 Explorer</h1>
          <p className="page-subtitle">
            Normalized SQL fingerprints aggregated per capture without exposing literal values.
          </p>
        </div>
        <span className="badge badge-ok">Mode: {query.data?.sqlFingerprintMode ?? 'UNKNOWN'}</span>
      </div>

      <div className="card" style={{ padding: 10 }}>
        <div className="toolbar">
          <div className="tabs" role="tablist" aria-label="SQL hotspot filter">
            <button
              role="tab"
              aria-selected={tab === 'all'}
              className={`tab-btn ${tab === 'all' ? 'active' : ''}`}
              onClick={() => setTab('all')}
            >
              All SQL Hotspots ({query.data?.hotspots.length ?? 0})
            </button>
            <button
              role="tab"
              aria-selected={tab === 'nplus1'}
              className={`tab-btn ${tab === 'nplus1' ? 'active' : ''}`}
              onClick={() => setTab('nplus1')}
            >
              N+1 Suspected (
              {(query.data?.hotspots ?? []).filter((h) => h.nPlusOneSuspectedLeases > 0).length})
            </button>
          </div>

          <div className="spacer" />

          <label style={{ fontSize: 12, color: 'var(--text-muted)' }}>
            Sort:
            <select
              className="select"
              style={{ marginLeft: 6 }}
              value={sortBy}
              onChange={(e) => setSortBy(e.target.value)}
            >
              <option value="totalTime">Total Time</option>
              <option value="count">Execution Count</option>
              <option value="p95">P95 Latency</option>
              <option value="nPlusOne">N+1 Suspected Leases</option>
            </select>
          </label>

          <label style={{ fontSize: 12, color: 'var(--text-muted)' }}>
            N+1 Threshold:
            <input
              type="number"
              min={2}
              max={100}
              className="input mono-num"
              style={{ width: 64, marginLeft: 6 }}
              value={thresholdDraft}
              onChange={(e) => {
                setThresholdDraft(e.target.value);
                const parsed = Number.parseInt(e.target.value, 10);
                if (Number.isFinite(parsed) && parsed >= 2 && parsed <= 100) {
                  setThreshold(parsed);
                }
              }}
              onBlur={() => commitThreshold(thresholdDraft)}
            />
          </label>
        </div>
      </div>

      <div className="card" style={{ opacity: query.isPlaceholderData ? 0.72 : 1 }}>
        {rows.length === 0 ? (
          <div className="empty-state">No matching SQL fingerprints found.</div>
        ) : (
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th style={{ width: 28 }} />
                  <th>Kind</th>
                  <th>Normalized Template</th>
                  <th>Count</th>
                  <th>Total Time</th>
                  <th>P95</th>
                  <th>Max / Lease</th>
                  <th>N+1 Leases</th>
                </tr>
              </thead>
              <tbody>
                {rows.map((h) => {
                  const isOpen = expanded === h.sqlFingerprint;
                  const toggle = () => setExpanded(isOpen ? null : h.sqlFingerprint);
                  return (
                    <Fragment key={h.sqlFingerprint}>
                      <tr
                        className="clickable"
                        tabIndex={0}
                        aria-expanded={isOpen}
                        onClick={toggle}
                        onKeyDown={(e) => {
                          if (e.key === 'Enter' || e.key === ' ') {
                            e.preventDefault();
                            toggle();
                          }
                        }}
                      >
                        <td>{isOpen ? <ChevronDown size={14} /> : <ChevronRight size={14} />}</td>
                        <td>
                          <span className="badge badge-muted">{h.sqlKind}</span>
                        </td>
                        <td>
                          <code className="sql-code">{h.sqlTemplate ?? h.sqlFingerprint}</code>
                        </td>
                        <td className="mono-num">{h.executionCount.toLocaleString()}</td>
                        <td className="mono-num">
                          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                            <span>{formatMs(h.totalDurationMs)}</span>
                            <span className="share-bar-bg">
                              <span
                                className="share-bar-fill"
                                style={{
                                  width: `${Math.max(3, (h.totalDurationMs / maxTotalMs) * 100)}%`,
                                }}
                              />
                            </span>
                          </div>
                        </td>
                        <td className="mono-num">{formatMs(h.p95DurationMs)}</td>
                        <td className="mono-num">{h.maxPerLeaseRepeat}</td>
                        <td className="mono-num">
                          {h.nPlusOneSuspectedLeases > 0 ? (
                            <span className="badge badge-warn">{h.nPlusOneSuspectedLeases}</span>
                          ) : (
                            '0'
                          )}
                        </td>
                      </tr>
                      {isOpen && (
                        <tr>
                          <td colSpan={8} style={{ background: 'var(--bg-canvas)' }}>
                            <div style={{ padding: '8px 12px', display: 'flex', flexDirection: 'column', gap: 6 }}>
                              <div className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                                Fingerprint: {h.sqlFingerprint} · Avg: {formatMs(h.avgDurationMs)}
                              </div>
                              <div>
                                <strong>Affected Routes:</strong>{' '}
                                {h.affectedRoutes.length > 0 ? (
                                  h.affectedRoutes.map((r) => (
                                    <span key={r} className="badge badge-muted mono" style={{ marginRight: 6 }}>
                                      {r}
                                    </span>
                                  ))
                                ) : (
                                  <span style={{ color: 'var(--text-muted)' }}>—</span>
                                )}
                              </div>
                              <div>
                                <strong>Sample Leases:</strong>{' '}
                                {h.sampleLeaseIds.map((lid) => (
                                  <button
                                    key={lid}
                                    className="link-btn"
                                    style={{ marginRight: 8 }}
                                    onClick={(e) => {
                                      e.stopPropagation();
                                      onSelectLease(lid);
                                    }}
                                  >
                                    Lease #{lid}
                                  </button>
                                ))}
                              </div>
                            </div>
                          </td>
                        </tr>
                      )}
                    </Fragment>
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
