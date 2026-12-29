import { useEffect, useRef, useState } from 'react';
import { X } from 'lucide-react';
import { useLeaseDetail } from '../../api/queries';
import { ExpandableSql } from '../common/SqlText';
import { useI18n } from '../../i18n';
import { AttributionPill, ErrorBanner } from '../common/CommonBadges';
import { categoryColor, formatNanosAsMs, formatPercent } from '../common/format';

import { useQuery } from '@tanstack/react-query';
import { api } from '../../api/client';

type DrawerTab = 'ops' | 'slices' | 'locks';

export function InspectorDrawer({
  captureId,
  leaseId,
  isLive = false,
  onClose,
  onSelectLease,
}: {
  captureId: string | undefined;
  leaseId: number | null;
  isLive?: boolean;
  onClose: () => void;
  onSelectLease: (id: number) => void;
}) {
  const { locale, t, catLabel } = useI18n();
  const [width, setWidth] = useState(420);
  const [tab, setTab] = useState<DrawerTab>('ops');
  const [showAllSlices, setShowAllSlices] = useState(false);
  const resizeState = useRef<{ pointerId: number; startX: number; startWidth: number } | null>(null);

  const detailQuery = useLeaseDetail(captureId, isLive ? null : leaseId);
  const requestId = detailQuery.data?.acquiredRequestId;
  const flow = useQuery({
    queryKey: ['request-flow', captureId, requestId],
    enabled: !isLive && !!captureId && requestId != null,
    queryFn: ({ signal }) => api.requestFlow(captureId!, requestId!, signal),
  });
  const steps = flow.data ?? [];
  const origin = steps[0]?.startNanos ?? 0;
  const span = steps.reduce((m, step) => Math.max(m, step.endNanos - origin), 1);

  useEffect(() => {
    setShowAllSlices(false);
    setTab('ops');
  }, [leaseId, captureId]);

  if (leaseId === null) return null;

  const handlePointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    e.preventDefault();
    e.currentTarget.setPointerCapture(e.pointerId);
    resizeState.current = { pointerId: e.pointerId, startX: e.clientX, startWidth: width };
  };

  const handlePointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    const st = resizeState.current;
    if (!st || st.pointerId !== e.pointerId) return;
    const next = Math.min(720, Math.max(320, st.startWidth + (st.startX - e.clientX)));
    setWidth(next);
  };

  const handlePointerEnd = (e: React.PointerEvent<HTMLDivElement>) => {
    if (e.currentTarget.hasPointerCapture(e.pointerId)) {
      e.currentTarget.releasePointerCapture(e.pointerId);
    }
    if (resizeState.current?.pointerId === e.pointerId) {
      resizeState.current = null;
    }
  };

  const d = detailQuery.data;

  const visibleSlices = d ? (showAllSlices ? d.slices : d.slices.slice(0, 30)) : [];

  return (
    <aside className="drawer" style={{ width }} aria-label="Lease inspector">
      <div
        className="drawer-resize-handle"
        role="separator"
        aria-orientation="vertical"
        aria-label="Resize inspector drawer"
        onPointerDown={handlePointerDown}
        onPointerMove={handlePointerMove}
        onPointerUp={handlePointerEnd}
        onPointerCancel={handlePointerEnd}
        onLostPointerCapture={() => {
          resizeState.current = null;
        }}
      />
      <div className="drawer-header">
        <div>
          <div style={{ fontWeight: 700, fontSize: 14 }} className="mono-num">
            Lease #{leaseId}
            {d?.mysqlConnectionId !== null && d?.mysqlConnectionId !== undefined && (
              <span style={{ color: 'var(--text-muted)', fontWeight: 500, marginLeft: 8, fontSize: 12 }}>
                Conn #{d.mysqlConnectionId}
              </span>
            )}
          </div>
          {d?.routeTemplate && (
            <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }} className="mono">
              {d.routeTemplate}
            </div>
          )}
        </div>
        <button className="btn btn-ghost btn-icon" onClick={onClose} aria-label={t.close}>
          <X size={14} />
        </button>
      </div>

      {!isLive && d && (
        <div className="drawer-summary">
          <div style={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: 6 }}>
            <span className={`badge ${d.leaseStatus === 'CLOSED' ? 'badge-ok' : 'badge-warn'}`}>
              {d.leaseStatus}
            </span>
            {d.hasLockWait && <span className="badge badge-error">LOCK WAIT</span>}
            {d.osivExtended && <span className="badge badge-warn">OSIV</span>}
            {d.postTxIdleHold && (
              <span className="badge badge-muted" title={t.postTxIdleHint}>
                {t.badgePostTxIdle}
              </span>
            )}
            {d.hasOverlappingEvents && <span className="badge badge-warn">OVERLAP</span>}
            {!d.slicesExactMatch && <span className="badge badge-error">{t.sumMismatch}</span>}
          </div>

          <div className="toolbar" style={{ fontSize: 11.5, color: 'var(--text-secondary)', gap: 14 }}>
            <span>
              <span style={{ color: 'var(--text-muted)' }}>{t.legendWait}</span>{' '}
              <strong className="mono-num" style={{ color: 'var(--text-primary)' }}>
                {formatNanosAsMs(d.acquireWaitNanos)}
              </strong>
            </span>
            <span>
              <span style={{ color: 'var(--text-muted)' }}>{t.colDuration}</span>{' '}
              <strong className="mono-num" style={{ color: 'var(--text-primary)' }}>
                {formatNanosAsMs(d.durationNanos)}
              </strong>
            </span>
            {d.transaction && (
              <span className="mono-num" style={{ color: 'var(--text-muted)' }}>
                TX #{d.transaction.transactionId} ({d.transaction.managerType} · {d.transaction.outcome})
              </span>
            )}
          </div>

          {requestId != null && (
            <details style={{ maxHeight: 310, overflow: 'auto' }}>
              <summary style={{ cursor: 'pointer' }}>{locale === 'ko' ? '요청 흐름' : 'Request flow'} #{requestId} ({steps.length})</summary>
              {flow.error && <span role="alert">{flow.error.message}</span>}
              {steps.map((s, i) => (
                <div key={i} style={{ marginTop: 8, overflowWrap: 'anywhere' }}>
                  <div style={{ background: 'var(--border)', height: 5 }}>
                    <div style={{ background: 'var(--text-primary, currentColor)', height: 5, minWidth: 1,
                      marginLeft: ((s.startNanos - origin) / span * 100) + '%',
                      width: ((s.endNanos - s.startNanos) / span * 100) + '%' }} />
                  </div>
                  <small>+{((s.startNanos - origin) / 1e6).toFixed(2)} ms · {s.kind} · {s.outcome} · {((s.endNanos - s.startNanos) / 1e6).toFixed(2)} ms</small>
                  {s.transactionId != null && <small> TX #{s.transactionId}</small>}
                  {s.leaseId != null && <button className="link-btn" onClick={() => onSelectLease(s.leaseId!)}>Lease #{s.leaseId}</button>}
                  {s.fingerprint && <code> {s.fingerprint.slice(0, 12)}</code>}
                  {s.site && <div className="mono">{s.site}</div>}
                </div>
              ))}
            </details>
          )}
          {d.callSite && (
            <div
              className="mono"
              style={{
                display: 'flex',
                flexDirection: 'column',
                gap: 2,
                fontSize: 11,
                color: 'var(--text-secondary)',
                padding: '6px 8px',
                borderRadius: 6,
                background: 'var(--bg-canvas)',
                border: '1px solid var(--border-subtle)',
                overflowWrap: 'anywhere',
              }}
            >
              <span style={{ color: 'var(--text-muted)', fontSize: 10, letterSpacing: '0.04em', whiteSpace: 'nowrap' }}>
                CALL SITE
              </span>
              <span>{d.callSite}</span>
            </div>
          )}

          <div
            style={{
              display: 'flex',
              height: 10,
              borderRadius: 4,
              overflow: 'hidden',
              background: 'var(--border-subtle)',
            }}
          >
            {d.slices.map((s) => {
              const ratio = d.durationNanos > 0 ? s.durationNanos / d.durationNanos : 0;
              return (
                <div
                  key={s.sliceOrder}
                  style={{
                    width: `${Math.max(ratio * 100, 0)}%`,
                    background: categoryColor(s.attribution),
                  }}
                  title={`${catLabel(s.attribution)}: ${formatNanosAsMs(s.durationNanos)} (${formatPercent(ratio)})`}
                />
              );
            })}
          </div>

          <div className="tabs" role="tablist">
            <button
              role="tab"
              aria-selected={tab === 'ops'}
              className={`tab-btn ${tab === 'ops' ? 'active' : ''}`}
              onClick={() => setTab('ops')}
            >
              {locale === 'ko' ? `SQL · 호출 (${d.operations.length})` : `SQL / Ops (${d.operations.length})`}
            </button>
            <button
              role="tab"
              aria-selected={tab === 'slices'}
              className={`tab-btn ${tab === 'slices' ? 'active' : ''}`}
              onClick={() => setTab('slices')}
            >
              {locale === 'ko' ? `시간 구간 (${d.slices.length})` : `Slices (${d.slices.length})`}
            </button>
            {d.lockWaitEdges.length > 0 && (
              <button
                role="tab"
                aria-selected={tab === 'locks'}
                className={`tab-btn ${tab === 'locks' ? 'active' : ''}`}
                onClick={() => setTab('locks')}
              >
                {locale === 'ko' ? `락 근거 (${d.lockWaitEdges.length})` : `Locks (${d.lockWaitEdges.length})`}
              </button>
            )}
          </div>
        </div>
      )}

      <div className="drawer-body">
        {isLive && (
          <div className="banner banner-info">
            <span>{t.inspectorLiveNote}</span>
          </div>
        )}
        {!isLive && detailQuery.isLoading && (
          <div style={{ color: 'var(--text-muted)' }}>{t.loading}</div>
        )}
        {!isLive && detailQuery.error && <ErrorBanner error={detailQuery.error} />}

        {!isLive && d && tab === 'ops' && (
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>{t.colMethod}</th>
                  <th>{t.colSqlInfo}</th>
                  <th style={{ textAlign: 'right' }}>{t.colDuration}</th>
                </tr>
              </thead>
              <tbody>
                {d.operations.map((op) => (
                  <tr key={op.eventId}>
                    <td className="mono" style={{ whiteSpace: 'nowrap', color: 'var(--text-secondary)' }}>
                      {op.jdbcMethod}
                    </td>
                    <td>
                      {op.sqlTemplate ? (
                        <ExpandableSql sql={op.sqlTemplate} />
                      ) : op.sqlFingerprint ? (
                        <code className="sql-code">{op.sqlFingerprint}</code>
                      ) : (
                        <span style={{ color: 'var(--text-muted)' }}>{op.outcome}</span>
                      )}
                      {op.errorClass && (
                        <div style={{ color: 'var(--status-error)', fontSize: 11 }}>{op.errorClass}</div>
                      )}
                    </td>
                    <td className="mono-num" style={{ textAlign: 'right' }}>
                      {formatNanosAsMs(op.durationNanos)}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}

        {!isLive && d && tab === 'slices' && (
          <>
            {d.slices.length > 30 && (
              <div style={{ display: 'flex', justifyContent: 'flex-end' }}>
                <button className="btn btn-sm" onClick={() => setShowAllSlices((prev) => !prev)}>
                  {showAllSlices ? t.showFirst30 : t.showAllSlices(d.slices.length)}
                </button>
              </div>
            )}
            <div className="table-wrap">
              <table className="data-table">
                <thead>
                  <tr>
                    <th>{t.colCategory}</th>
                    <th>{t.colStart}</th>
                    <th style={{ textAlign: 'right' }}>{t.colDuration}</th>
                  </tr>
                </thead>
                <tbody>
                  {visibleSlices.map((s) => (
                    <tr key={s.sliceOrder}>
                      <td>
                        <AttributionPill category={s.attribution} />
                      </td>
                      <td className="mono-num">{formatNanosAsMs(s.startOffsetNanos)}</td>
                      <td className="mono-num" style={{ textAlign: 'right' }}>
                        {formatNanosAsMs(s.durationNanos)}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </>
        )}

        {!isLive && d && tab === 'locks' && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
            {d.lockWaitEdges.map((edge) => (
              <div
                key={edge.edgeId}
                style={{
                  padding: 10,
                  borderRadius: 8,
                  border: '1px solid rgba(248, 113, 113, 0.3)',
                  background: 'var(--bg-canvas)',
                  fontSize: 11.5,
                }}
              >
                <div style={{ display: 'flex', justifyContent: 'space-between', gap: 6 }}>
                  <span className="mono-num">
                    Waiter:{' '}
                    {edge.waiterLeaseId !== null ? (
                      <button className="link-btn" onClick={() => onSelectLease(edge.waiterLeaseId!)}>
                        Lease #{edge.waiterLeaseId}
                      </button>
                    ) : (
                      `Conn #${edge.waiterConnId}`
                    )}
                  </span>
                  <span className="mono-num">
                    Blocker:{' '}
                    {edge.blockerLeaseId !== null ? (
                      <button className="link-btn" onClick={() => onSelectLease(edge.blockerLeaseId!)}>
                        Lease #{edge.blockerLeaseId}
                      </button>
                    ) : (
                      `Conn #${edge.blockerConnId}`
                    )}
                  </span>
                </div>
                <div style={{ color: 'var(--text-muted)', marginTop: 4 }} className="mono">
                  {edge.lockTable ?? '—'}.{edge.lockIndex ?? '—'} · {edge.lockMode ?? edge.lockType ?? ''}
                </div>
              </div>
            ))}
          </div>
        )}
      </div>
    </aside>
  );
}
