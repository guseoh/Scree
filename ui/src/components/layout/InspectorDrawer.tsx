import { useRef, useState } from 'react';
import { X } from 'lucide-react';
import { useLeaseDetail } from '../../api/queries';
import { AttributionPill, ErrorBanner } from '../common/CommonBadges';
import { categoryColor, formatNanosAsMs, formatPercent } from '../common/format';

export function InspectorDrawer({
  captureId,
  leaseId,
  onClose,
  onSelectLease,
}: {
  captureId: string | undefined;
  leaseId: number | null;
  onClose: () => void;
  onSelectLease: (id: number) => void;
}) {
  const [width, setWidth] = useState(420);
  const dragging = useRef(false);
  const detailQuery = useLeaseDetail(captureId, leaseId);

  if (leaseId === null) return null;

  const startResize = (e: React.MouseEvent) => {
    e.preventDefault();
    dragging.current = true;
    const startX = e.clientX;
    const startWidth = width;
    const onMove = (ev: MouseEvent) => {
      if (!dragging.current) return;
      const next = Math.min(720, Math.max(320, startWidth + (startX - ev.clientX)));
      setWidth(next);
    };
    const onUp = () => {
      dragging.current = false;
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
    };
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  };

  const d = detailQuery.data;

  return (
    <aside className="drawer" style={{ width }} aria-label="Lease inspector">
      <div className="drawer-resize-handle" onMouseDown={startResize} />
      <div className="drawer-header">
        <div>
          <div style={{ fontWeight: 700, fontSize: 14 }} className="mono-num">
            Lease #{leaseId}
          </div>
          {d?.routeTemplate && (
            <div style={{ fontSize: 11, color: 'var(--text-muted)' }} className="mono">
              {d.routeTemplate}
            </div>
          )}
        </div>
        <button className="btn btn-sm" onClick={onClose} aria-label="Close inspector">
          <X size={13} />
        </button>
      </div>

      <div className="drawer-body">
        {detailQuery.isLoading && <div style={{ color: 'var(--text-muted)' }}>Loading lease detail...</div>}
        {detailQuery.error && <ErrorBanner error={detailQuery.error} />}

        {d && (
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
                {d.slicesExactMatch ? 'Sum Exact' : 'Sum Mismatch'}
              </span>
            </div>

            <div className="grid-kpis" style={{ gridTemplateColumns: '1fr 1fr' }}>
              <div className="kpi-card">
                <span className="kpi-label">Acquire Wait</span>
                <span className="kpi-value" style={{ fontSize: 16 }}>
                  {formatNanosAsMs(d.acquireWaitNanos)}
                </span>
              </div>
              <div className="kpi-card">
                <span className="kpi-label">Lease Duration</span>
                <span className="kpi-value" style={{ fontSize: 16 }}>
                  {formatNanosAsMs(d.durationNanos)}
                </span>
              </div>
            </div>

            {d.transaction && (
              <div className="card" style={{ padding: 10 }}>
                <div className="card-title" style={{ marginBottom: 6 }}>
                  <span>Transaction #{d.transaction.transactionId}</span>
                  <span className="badge badge-muted">{d.transaction.outcome}</span>
                </div>
                <div style={{ fontSize: 11, color: 'var(--text-secondary)' }} className="mono-num">
                  {d.transaction.managerType} · {formatNanosAsMs(d.transaction.durationNanos)}
                  {d.transaction.ambiguous ? ' · AMBIGUOUS' : ''}
                </div>
              </div>
            )}

            <div>
              <div className="card-title">Exclusive Attribution Slices ({d.slices.length})</div>
              <div
                style={{
                  display: 'flex',
                  height: 14,
                  borderRadius: 4,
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
                        width: `${Math.max(ratio * 100, 0.5)}%`,
                        background: categoryColor(s.attribution),
                      }}
                      title={`${s.attribution}: ${formatNanosAsMs(s.durationNanos)} (${formatPercent(ratio)})`}
                    />
                  );
                })}
              </div>
              <div className="table-wrap">
                <table className="data-table">
                  <thead>
                    <tr>
                      <th>Category</th>
                      <th>Start</th>
                      <th>Duration</th>
                    </tr>
                  </thead>
                  <tbody>
                    {d.slices.slice(0, 30).map((s) => (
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
                <div className="card-title">Lock Wait Evidence ({d.lockWaitEdges.length})</div>
                <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                  {d.lockWaitEdges.map((edge) => (
                    <div
                      key={edge.edgeId}
                      style={{
                        padding: 8,
                        borderRadius: 6,
                        border: '1px solid rgba(248, 113, 113, 0.4)',
                        background: 'var(--bg-canvas)',
                        fontSize: 11,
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
              <div className="card-title">JDBC Operations ({d.operations.length})</div>
              <div className="table-wrap">
                <table className="data-table">
                  <thead>
                    <tr>
                      <th>Method</th>
                      <th>SQL / Info</th>
                      <th>Duration</th>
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
