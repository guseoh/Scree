import { useEffect, useRef, useState } from 'react';
import { X } from 'lucide-react';
import { useLeaseDetail } from '../../api/queries';
import { useI18n } from '../../i18n';
import { AttributionPill, ErrorBanner } from '../common/CommonBadges';
import { categoryColor, formatNanosAsMs, formatPercent } from '../common/format';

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
  const { t, catLabel } = useI18n();
  const [width, setWidth] = useState(440);
  const [showAllSlices, setShowAllSlices] = useState(false);
  const resizeState = useRef<{ pointerId: number; startX: number; startWidth: number } | null>(null);

  const detailQuery = useLeaseDetail(captureId, isLive ? null : leaseId);

  useEffect(() => {
    setShowAllSlices(false);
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
          <div style={{ fontWeight: 700, fontSize: 15 }} className="mono-num">
            Lease #{leaseId}
          </div>
          {d?.routeTemplate && (
            <div style={{ fontSize: 11.5, color: 'var(--text-muted)' }} className="mono">
              {d.routeTemplate}
            </div>
          )}
        </div>
        <button className="btn btn-sm" onClick={onClose} aria-label={t.close}>
          <X size={13} />
        </button>
      </div>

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

        {!isLive && d && (
          <>
            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
              <span className={`badge ${d.leaseStatus === 'CLOSED' ? 'badge-ok' : 'badge-warn'}`}>
                {d.leaseStatus}
              </span>
              {d.mysqlConnectionId !== null && (
                <span className="badge badge-muted mono-num">Conn #{d.mysqlConnectionId}</span>
              )}
              {d.osivExtended && <span className="badge badge-warn">OSIV EXTENDED</span>}
              {d.hasLockWait && <span className="badge badge-error">LOCK WAIT</span>}
              {d.hasOverlappingEvents && <span className="badge badge-warn">OVERLAP → UNKNOWN</span>}
              <span className={`badge ${d.slicesExactMatch ? 'badge-ok' : 'badge-error'}`}>
                {d.slicesExactMatch ? t.sumExact : t.sumMismatch}
              </span>
            </div>

            <div className="grid-kpis" style={{ gridTemplateColumns: '1fr 1fr' }}>
              <div className="kpi-card subtle">
                <span className="kpi-label">{t.legendWait}</span>
                <span className="kpi-value" style={{ fontSize: 16 }}>
                  {formatNanosAsMs(d.acquireWaitNanos)}
                </span>
              </div>
              <div className="kpi-card subtle">
                <span className="kpi-label">{t.colDuration}</span>
                <span className="kpi-value" style={{ fontSize: 16 }}>
                  {formatNanosAsMs(d.durationNanos)}
                </span>
              </div>
            </div>

            {d.transaction && (
              <div className="card" style={{ padding: 11 }}>
                <div className="card-title" style={{ marginBottom: 6 }}>
                  <span>{t.txLabel(d.transaction.transactionId)}</span>
                  <span className="badge badge-muted">{d.transaction.outcome}</span>
                </div>
                <div style={{ fontSize: 11.5, color: 'var(--text-secondary)' }} className="mono-num">
                  {d.transaction.managerType} · {formatNanosAsMs(d.transaction.durationNanos)}
                  {d.transaction.ambiguous ? ' · AMBIGUOUS' : ''}
                </div>
              </div>
            )}

            <div>
              <div className="card-title">
                <span>{t.slicesTitle(d.slices.length)}</span>
                {d.slices.length > 30 && (
                  <button
                    className="btn btn-sm"
                    onClick={() => setShowAllSlices((prev) => !prev)}
                  >
                    {showAllSlices ? t.showFirst30 : t.showAllSlices(d.slices.length)}
                  </button>
                )}
              </div>
              <div
                style={{
                  display: 'flex',
                  height: 14,
                  borderRadius: 5,
                  overflow: 'hidden',
                  border: '1px solid var(--border-subtle)',
                  marginBottom: 8,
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
              <div className="table-wrap">
                <table className="data-table">
                  <thead>
                    <tr>
                      <th>{t.colCategory}</th>
                      <th>{t.colStart}</th>
                      <th>{t.colDuration}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {visibleSlices.map((s) => (
                      <tr key={s.sliceOrder}>
                        <td>
                          <AttributionPill category={s.attribution} />
                        </td>
                        <td className="mono-num">{formatNanosAsMs(s.startOffsetNanos)}</td>
                        <td className="mono-num">{formatNanosAsMs(s.durationNanos)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>

            {d.lockWaitEdges.length > 0 && (
              <div>
                <div className="card-title">{t.lockEvidenceTitle(d.lockWaitEdges.length)}</div>
                <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                  {d.lockWaitEdges.map((edge) => (
                    <div
                      key={edge.edgeId}
                      style={{
                        padding: 9,
                        borderRadius: 8,
                        border: '1px solid rgba(248, 113, 113, 0.4)',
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
                            `Conn #${edge.waiterConnId} (${edge.waiterMappingStatus})`
                          )}
                        </span>
                        <span className="mono-num">
                          Blocker:{' '}
                          {edge.blockerLeaseId !== null ? (
                            <button className="link-btn" onClick={() => onSelectLease(edge.blockerLeaseId!)}>
                              Lease #{edge.blockerLeaseId}
                            </button>
                          ) : (
                            `Conn #${edge.blockerConnId} (${edge.blockerMappingStatus})`
                          )}
                        </span>
                      </div>
                      <div style={{ color: 'var(--text-muted)', marginTop: 4 }} className="mono">
                        {edge.lockTable ?? '—'}.{edge.lockIndex ?? '—'} · {edge.lockType ?? ''} · {edge.lockMode ?? ''}
                      </div>
                    </div>
                  ))}
                </div>
              </div>
            )}

            <div>
              <div className="card-title">{t.jdbcOpsTitle(d.operations.length)}</div>
              <div className="table-wrap">
                <table className="data-table">
                  <thead>
                    <tr>
                      <th>{t.colMethod}</th>
                      <th>{t.colSqlInfo}</th>
                      <th>{t.colDuration}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {d.operations.map((op) => (
                      <tr key={op.eventId}>
                        <td className="mono" style={{ whiteSpace: 'nowrap' }}>
                          {op.jdbcMethod}
                        </td>
                        <td>
                          {op.sqlTemplate ? (
                            <code className="sql-code">{op.sqlTemplate}</code>
                          ) : op.sqlFingerprint ? (
                            <code className="sql-code">{op.sqlFingerprint}</code>
                          ) : (
                            <span style={{ color: 'var(--text-muted)' }}>{op.outcome}</span>
                          )}
                          {op.errorClass && (
                            <div style={{ color: 'var(--status-error)', fontSize: 11 }}>{op.errorClass}</div>
                          )}
                        </td>
                        <td className="mono-num" style={{ whiteSpace: 'nowrap' }}>
                          {formatNanosAsMs(op.durationNanos)}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          </>
        )}
      </div>
    </aside>
  );
}
