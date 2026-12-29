import { Fragment, useMemo, useState } from 'react';
import { ChevronDown, ChevronRight, Copy } from 'lucide-react';
import { useParams } from 'react-router-dom';
import { useSqlHotspots } from '../api/queries';
import { ErrorBanner } from '../components/common/CommonBadges';
import { useToast } from '../components/common/ToastContext';
import { formatMs } from '../components/common/format';
import { SqlText } from '../components/common/SqlText';
import { diffLookalikeSql, isPossiblyTruncated } from '../components/common/sqlDiff';
import { useI18n } from '../i18n';
import type { SqlHotspot } from '../types/scree';

const isNPlusOne = (h: SqlHotspot) => h.nPlusOneSuspectedRequests > 0 || h.nPlusOneSuspectedLeases > 0;

export function SqlPage({ onSelectLease }: { onSelectLease: (leaseId: number) => void }) {
  const { locale, t } = useI18n();
  const { notify } = useToast();
  const { id } = useParams();
  const [tab, setTab] = useState<'all' | 'nplus1' | 'writes'>('all');
  const [sortBy, setSortBy] = useState('totalTime');
  const [thresholdDraft, setThresholdDraft] = useState('5');
  const [threshold, setThreshold] = useState(5);
  const [expanded, setExpanded] = useState<string | null>(null);

  const query = useSqlHotspots(id, sortBy, threshold);

  const repeatedWrite = (h: SqlHotspot) =>
    ['INSERT', 'UPDATE', 'DELETE'].includes(h.sqlKind ?? '') &&
    Math.max(h.maxPerRequestRepeat, h.maxPerLeaseRepeat) >= threshold;

  const rows = useMemo(() => {
    const all = query.data?.hotspots ?? [];
    if (tab === 'writes') return all.filter(repeatedWrite);
    return tab === 'nplus1' ? all.filter(isNPlusOne) : all;
  }, [query.data, tab, threshold]);

  const sqlSegments = useMemo(
    () => diffLookalikeSql((query.data?.hotspots ?? []).map((h) => h.sqlTemplate)),
    [query.data],
  );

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

  const copySql = async (text: string) => {
    try {
      await navigator.clipboard.writeText(text);
    } catch {
      // ignore
    }
    notify(t.toastCopied, 'ok');
  };

  if (query.isLoading && !query.data) return <div className="empty-state">{t.loading}</div>;
  if (query.error) return <ErrorBanner error={query.error} />;

  return (
    <>
      <div className="page-header">
        <h1 className="page-title">{locale === 'ko' ? 'SQL 핫스팟' : 'SQL Hotspots'}</h1>
        <span className="badge badge-muted mono">{query.data?.sqlFingerprintMode ?? 'UNKNOWN'}</span>
      </div>

      <div className="control-bar">
        <div className="tabs" role="tablist" aria-label={t.sqlTitle}>
          <button
            role="tab"
            aria-selected={tab === 'all'}
            className={`tab-btn ${tab === 'all' ? 'active' : ''}`}
            onClick={() => setTab('all')}
          >
            {t.tabAllSql(query.data?.hotspots.length ?? 0)}
          </button>
          <button
            role="tab"
            aria-selected={tab === 'nplus1'}
            className={`tab-btn ${tab === 'nplus1' ? 'active' : ''}`}
            onClick={() => setTab('nplus1')}
          >
            {t.tabNPlusOne((query.data?.hotspots ?? []).filter(isNPlusOne).length)}
          </button>
          <button role="tab" aria-selected={tab === 'writes'}
            className={`tab-btn ${tab === 'writes' ? 'active' : ''}`} onClick={() => setTab('writes')}>
            {locale === 'ko' ? '반복 쓰기' : 'Repeated writes'} ({(query.data?.hotspots ?? []).filter(repeatedWrite).length})
          </button>
        </div>

        <div className="toolbar">
          <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 12, color: 'var(--text-muted)' }}>
            {t.sortLabel}
            <select
              className="select select-compact"
              value={sortBy}
              onChange={(e) => setSortBy(e.target.value)}
            >
              <option value="totalTime">{t.sortTotalTime}</option>
              <option value="count">{t.sortCount}</option>
              <option value="p95">{t.sortP95}</option>
              <option value="nPlusOne">{t.sortNPlusOne}</option>
            </select>
          </label>

          <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 12, color: 'var(--text-muted)' }}>
            {t.thresholdLabel}
            <input
              type="number"
              min={2}
              max={100}
              className="input mono-num"
              style={{ width: 58, height: 30 }}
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
          <div className="empty-state">{t.noSqlMsg}</div>
        ) : (
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th style={{ width: 24 }} />
                  <th>{t.colKind}</th>
                  <th>{t.colTemplate}</th>
                  <th>{t.colCount}</th>
                  <th>{t.colTotalTime}</th>
                  <th>P95</th>
                  <th>{t.colMaxRequest}</th>
                  <th>{t.colMaxLease}</th>
                  <th>{t.colNPlusOneRequests}</th>
                  <th>{t.colNPlusOneLeases}</th>
                </tr>
              </thead>
              <tbody>
                {rows.map((h) => {
                  const isOpen = expanded === h.sqlFingerprint;
                  const toggle = () => setExpanded(isOpen ? null : h.sqlFingerprint);
                  const displaySql = h.sqlTemplate ?? h.sqlFingerprint;
                  const segments = sqlSegments.get(displaySql);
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
                        <td>{isOpen ? <ChevronDown size={13} /> : <ChevronRight size={13} />}</td>
                        <td>
                          <span className="badge badge-muted">{h.sqlKind}</span>
                        </td>
                        <td>
                          <SqlText sql={displaySql} segments={segments} />
                          {isPossiblyTruncated(h.sqlTemplate) && (
                            <div className="sql-note mono">
                              {t.sqlTruncatedShort} · {h.sqlFingerprint}
                            </div>
                          )}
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
                        <td className="mono-num">{h.maxPerRequestRepeat}</td>
                        <td className="mono-num">{h.maxPerLeaseRepeat}</td>
                        <td className="mono-num">
                          {h.nPlusOneSuspectedRequests > 0 ? (
                            <span className="badge badge-warn">{h.nPlusOneSuspectedRequests}</span>
                          ) : (
                            '0'
                          )}
                        </td>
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
                          <td colSpan={10} style={{ background: 'var(--bg-canvas)' }}>
                            <div style={{ padding: '8px 10px', display: 'flex', flexDirection: 'column', gap: 8 }}>
                              <div className="toolbar" style={{ justifyContent: 'space-between' }}>
                                <span className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                                  {h.sqlFingerprint} · Avg {formatMs(h.avgDurationMs)}
                                </span>
                                <button
                                  className="btn btn-sm"
                                  onClick={(e) => {
                                    e.stopPropagation();
                                    void copySql(displaySql);
                                  }}
                                >
                                  <Copy size={11} /> {t.copy}
                                </button>
                              </div>
                              <div>
                                <SqlText sql={displaySql} segments={segments} full />
                              </div>
                              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 14, fontSize: 12 }}>
                                <span>
                                  <span style={{ color: 'var(--text-muted)' }}>{t.affectedRoutes}</span>{' '}
                                  {h.affectedRoutes.length > 0 ? (
                                    h.affectedRoutes.map((r) => (
                                      <span key={r} className="badge badge-muted mono" style={{ marginLeft: 4 }}>
                                        {r}
                                      </span>
                                    ))
                                  ) : (
                                    <span>—</span>
                                  )}
                                </span>
                                <span>
                                  <span style={{ color: 'var(--text-muted)' }}>{t.sampleLeases}</span>{' '}
                                  {h.sampleLeaseIds.map((lid) => (
                                    <button
                                      key={lid}
                                      className="link-btn"
                                      style={{ marginLeft: 8 }}
                                      onClick={(e) => {
                                        e.stopPropagation();
                                        onSelectLease(lid);
                                      }}
                                    >
                                      Lease #{lid}
                                    </button>
                                  ))}
                                </span>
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
