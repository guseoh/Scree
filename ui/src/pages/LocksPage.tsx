import { useMemo } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { useLocks } from '../api/queries';
import { ErrorBanner } from '../components/common/CommonBadges';
import { formatNanosAsMs } from '../components/common/format';
import type { LockEdgeAggregate, LockNode } from '../types/scree';

const NODE_W = 200;
const NODE_H = 48;

function edgeKey(e: LockEdgeAggregate): string {
  return `${e.waiterNodeId}|${e.blockerNodeId}|${e.lockTable ?? ''}|${e.lockIndex ?? ''}|${e.lockType ?? ''}|${e.lockMode ?? ''}|${e.firstObservedNanos}`;
}

export function LocksPage({ onSelectLease }: { onSelectLease: (leaseId: number) => void }) {
  const { id } = useParams();
  const navigate = useNavigate();
  const query = useLocks(id);

  const layout = useMemo(() => {
    const data = query.data;
    if (!data || data.nodes.length === 0) return null;
    const nodeMap = new Map<string, LockNode>();
    data.nodes.forEach((n) => nodeMap.set(n.nodeId, n));

    const waiterIds = new Set(data.edges.map((e) => e.waiterNodeId));
    const blockerIds = new Set(data.edges.map((e) => e.blockerNodeId));
    const leftNodes: LockNode[] = [];
    const rightNodes: LockNode[] = [];
    for (const n of data.nodes) {
      if (waiterIds.has(n.nodeId) && !blockerIds.has(n.nodeId)) leftNodes.push(n);
      else if (blockerIds.has(n.nodeId) && !waiterIds.has(n.nodeId)) rightNodes.push(n);
      else if (leftNodes.length <= rightNodes.length) leftNodes.push(n);
      else rightNodes.push(n);
    }

    const rowGap = 86;
    const h = Math.max(leftNodes.length, rightNodes.length, 1) * rowGap + 64;
    const pos = new Map<string, { x: number; y: number }>();
    leftNodes.forEach((n, idx) => pos.set(n.nodeId, { x: 150, y: 52 + idx * rowGap }));
    rightNodes.forEach((n, idx) => pos.set(n.nodeId, { x: 610, y: 52 + idx * rowGap }));

    // Track parallel edges between the same unordered pair so curves don't overlap
    const pairCounts = new Map<string, number>();
    const pairSeen = new Map<string, number>();
    for (const e of data.edges) {
      const k = [e.waiterNodeId, e.blockerNodeId].sort().join('::');
      pairCounts.set(k, (pairCounts.get(k) ?? 0) + 1);
    }
    const edgeOffsets = new Map<string, { slot: number; total: number }>();
    for (const e of data.edges) {
      const k = [e.waiterNodeId, e.blockerNodeId].sort().join('::');
      const slot = pairSeen.get(k) ?? 0;
      pairSeen.set(k, slot + 1);
      edgeOffsets.set(edgeKey(e), { slot, total: pairCounts.get(k) ?? 1 });
    }

    return { height: h, pos, nodeMap, edgeOffsets };
  }, [query.data]);

  if (query.isLoading) return <div className="empty-state">Loading lock contention graph...</div>;
  if (query.error) return <ErrorBanner error={query.error} />;
  const data = query.data;
  if (!data) return <div className="empty-state">No lock data found.</div>;

  const cap = id ? encodeURIComponent(id) : '';
  const maxSamples = Math.max(...data.edges.map((e) => e.observedSamples), 1);

  return (
    <>
      <div className="page-header">
        <div>
          <h1 className="page-title">Lock Contention Graph & Table</h1>
          <p className="page-subtitle">
            MySQL Performance Schema Blocker ↔ Waiter observations mapped by PROCESSLIST_ID & time window.
          </p>
        </div>
      </div>

      <div className="grid-kpis">
        <div className="kpi-card">
          <span className="kpi-label">Lock Polling</span>
          <span className="kpi-value" style={{ fontSize: 16 }}>
            {data.polling.enabled ? 'ENABLED' : 'DISABLED'}
          </span>
          <span className="kpi-sub">
            Interval: {data.polling.configuredIntervalMs ?? '—'} ms
          </span>
        </div>
        <div className="kpi-card">
          <span className="kpi-label">Poll Samples</span>
          <span className="kpi-value">{data.polling.sampleCount}</span>
          <span className="kpi-sub">Failed: {data.polling.failedSampleCount}</span>
        </div>
        <div className="kpi-card">
          <span className="kpi-label">POLL_GAP Blind Spots</span>
          <span
            className="kpi-value"
            style={{ color: data.polling.pollGaps.length > 0 ? 'var(--status-warn)' : undefined }}
          >
            {data.polling.pollGaps.length}
          </span>
          <span className="kpi-sub">Unobserved gaps shown honestly</span>
        </div>
        <div className="kpi-card">
          <span className="kpi-label">Aggregated Edges</span>
          <span className="kpi-value">{data.edges.length}</span>
          <span className="kpi-sub">{data.nodes.length} nodes</span>
        </div>
      </div>

      {data.polling.pollGaps.length > 0 && (
        <div className="banner banner-warn">
          <span>
            <strong>POLL_GAP detected:</strong>{' '}
            {data.polling.pollGaps
              .slice(0, 5)
              .map((g) => `${formatNanosAsMs(g.fromNanos, 0)} → ${formatNanosAsMs(g.toNanos, 0)}`)
              .join(' · ')}
          </span>
        </div>
      )}

      <div className="card">
        <div className="card-title">
          <span>Blocker ↔ Waiter Graph</span>
          <span style={{ fontSize: 11, color: 'var(--text-muted)' }}>
            Solid line = MATCHED · Dashed = AMBIGUOUS · Thickness = sample count
          </span>
        </div>

        {!layout || data.edges.length === 0 ? (
          <div className="empty-state">No MySQL lock wait observations recorded in this capture.</div>
        ) : (
          <svg
            viewBox={`0 0 760 ${layout.height}`}
            width="100%"
            role="img"
            aria-label="Lock contention dependency graph"
            style={{ maxHeight: 440, background: 'var(--bg-canvas)', borderRadius: 6 }}
          >
            <defs>
              <marker id="lock-arrow" markerWidth="10" markerHeight="7" refX="9" refY="3.5" orient="auto">
                <polygon points="0 0, 10 3.5, 0 7" fill="var(--cat-lock)" />
              </marker>
            </defs>

            {data.edges.map((e) => {
              const key = edgeKey(e);
              const from = layout.pos.get(e.waiterNodeId);
              const to = layout.pos.get(e.blockerNodeId);
              if (!from || !to) return null;

              const strokeW = 1.5 + (e.observedSamples / maxSamples) * 4.5;
              const ambiguous =
                e.waiterMappingStatus === 'AMBIGUOUS' || e.blockerMappingStatus === 'AMBIGUOUS';

              const meta = layout.edgeOffsets.get(key) ?? { slot: 0, total: 1 };
              const spread = (meta.slot - (meta.total - 1) / 2) * 34;

              let pathD: string;
              let labelX: number;
              let labelY: number;

              const sameCol = Math.abs(from.x - to.x) < 1;
              if (sameCol) {
                const side = from.x < 380 ? -1 : 1;
                const ax = from.x + side * (NODE_W / 2);
                const ay = from.y;
                const bx = to.x + side * (NODE_W / 2);
                const by = to.y;
                const cx = ax + side * (62 + Math.abs(spread));
                const cy = (ay + by) / 2;
                pathD = `M ${ax} ${ay} Q ${cx} ${cy} ${bx} ${by}`;
                labelX = 0.25 * ax + 0.5 * cx + 0.25 * bx;
                labelY = 0.25 * ay + 0.5 * cy + 0.25 * by - 6;
              } else {
                const dir = to.x > from.x ? 1 : -1;
                const x1 = from.x + dir * (NODE_W / 2);
                const y1 = from.y;
                const x2 = to.x - dir * (NODE_W / 2 + 2);
                const y2 = to.y;
                const mx = (x1 + x2) / 2;
                const my = (y1 + y2) / 2 + spread;
                pathD = `M ${x1} ${y1} Q ${mx} ${my} ${x2} ${y2}`;
                labelX = mx;
                labelY = 0.25 * y1 + 0.5 * my + 0.25 * y2 - 6;
              }

              return (
                <g key={key}>
                  <path
                    d={pathD}
                    fill="none"
                    stroke="var(--cat-lock)"
                    strokeWidth={strokeW}
                    strokeDasharray={ambiguous ? '6 4' : undefined}
                    markerEnd="url(#lock-arrow)"
                    opacity={0.85}
                  />
                  <text
                    x={labelX}
                    y={labelY}
                    textAnchor="middle"
                    fill="var(--text-primary)"
                    fontSize="10"
                    fontFamily="var(--font-mono)"
                  >
                    {e.lockTable ?? 'lock'}.{e.lockIndex ?? '*'} ({e.observedSamples}x · {e.lockMode ?? ''})
                  </text>
                </g>
              );
            })}

            {data.nodes.map((n) => {
              const p = layout.pos.get(n.nodeId);
              if (!p) return null;
              const isExternal = n.kind === 'EXTERNAL_SESSION';
              const stroke = isExternal
                ? 'var(--cat-residual)'
                : n.kind === 'AMBIGUOUS_SESSION'
                  ? 'var(--cat-wait)'
                  : 'var(--cat-jdbc-exec)';
              const interactive = n.leaseId !== null;
              return (
                <g
                  key={n.nodeId}
                  transform={`translate(${p.x - NODE_W / 2}, ${p.y - NODE_H / 2})`}
                  style={{ cursor: interactive ? 'pointer' : 'default' }}
                  role={interactive ? 'button' : undefined}
                  tabIndex={interactive ? 0 : undefined}
                  aria-label={
                    interactive
                      ? `Open inspector for Lease #${n.leaseId}`
                      : `Connection #${n.mysqlConnectionId} (${n.kind})`
                  }
                  onClick={() => {
                    if (n.leaseId !== null) onSelectLease(n.leaseId);
                  }}
                  onKeyDown={(e) => {
                    if (interactive && (e.key === 'Enter' || e.key === ' ')) {
                      e.preventDefault();
                      onSelectLease(n.leaseId!);
                    }
                  }}
                >
                  <rect
                    width={NODE_W}
                    height={NODE_H}
                    rx={6}
                    fill="var(--bg-surface)"
                    stroke={stroke}
                    strokeWidth={1.5}
                    strokeDasharray={isExternal ? '4 3' : undefined}
                  />
                  <text
                    x={10}
                    y={19}
                    fill="var(--text-primary)"
                    fontSize="12"
                    fontWeight="700"
                    fontFamily="var(--font-mono)"
                  >
                    {n.leaseId !== null ? `Lease #${n.leaseId}` : `Conn #${n.mysqlConnectionId}`}
                  </text>
                  <text
                    x={10}
                    y={36}
                    fill="var(--text-muted)"
                    fontSize="10"
                    fontFamily="var(--font-mono)"
                  >
                    {n.route ? n.route.slice(0, 26) : n.kind}
                  </text>
                </g>
              );
            })}
          </svg>
        )}
      </div>

      <div className="card">
        <div className="card-title">Lock Wait Edge Details</div>
        <div className="table-wrap">
          <table className="data-table">
            <thead>
              <tr>
                <th>Waiter</th>
                <th>Blocker</th>
                <th>Table / Index / Mode</th>
                <th>Samples</th>
                <th>Observed Window</th>
                <th>Action</th>
              </tr>
            </thead>
            <tbody>
              {data.edges.map((e) => {
                const wn = layout?.nodeMap.get(e.waiterNodeId);
                const bn = layout?.nodeMap.get(e.blockerNodeId);
                return (
                  <tr key={edgeKey(e)}>
                    <td>
                      {wn?.leaseId !== null && wn?.leaseId !== undefined ? (
                        <button className="link-btn" onClick={() => onSelectLease(wn.leaseId!)}>
                          Lease #{wn.leaseId}
                        </button>
                      ) : (
                        <span className="mono-num">Conn #{wn?.mysqlConnectionId ?? '?'}</span>
                      )}{' '}
                      <span className="badge badge-muted">{e.waiterMappingStatus}</span>
                    </td>
                    <td>
                      {bn?.leaseId !== null && bn?.leaseId !== undefined ? (
                        <button className="link-btn" onClick={() => onSelectLease(bn.leaseId!)}>
                          Lease #{bn.leaseId}
                        </button>
                      ) : (
                        <span className="mono-num">Conn #{bn?.mysqlConnectionId ?? '?'}</span>
                      )}{' '}
                      <span className="badge badge-muted">{e.blockerMappingStatus}</span>
                    </td>
                    <td className="mono">
                      {e.lockTable ?? '—'}.{e.lockIndex ?? '—'} · {e.lockType ?? ''} · {e.lockMode ?? ''}
                    </td>
                    <td className="mono-num">{e.observedSamples}</td>
                    <td className="mono-num">
                      {formatNanosAsMs(e.firstObservedNanos)} → {formatNanosAsMs(e.lastObservedNanos)}
                    </td>
                    <td>
                      <button
                        className="btn btn-sm"
                        onClick={() => {
                          const pad = 200_000_000;
                          const from = Math.max(0, e.firstObservedNanos - pad);
                          const to = e.lastObservedNanos + pad;
                          navigate(`/captures/${cap}/timeline?fromNanos=${from}&toNanos=${to}`);
                        }}
                      >
                        Jump Timeline
                      </button>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </div>
    </>
  );
}
