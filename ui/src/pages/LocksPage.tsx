import { useMemo } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { useLocks } from '../api/queries';
import { ErrorBanner } from '../components/common/CommonBadges';
import { formatNanosAsMs } from '../components/common/format';
import { useI18n } from '../i18n';
import type { LockEdgeAggregate, LockNode } from '../types/scree';

const NODE_W = 192;
const NODE_H = 50;
const COL_GAP = 184;
const ROW_GAP = 92;
const PAD_X = 36;
const PAD_Y = 52;

function edgeKey(e: LockEdgeAggregate): string {
  return `${e.waiterNodeId}|${e.blockerNodeId}|${e.lockTable ?? ''}|${e.lockIndex ?? ''}|${e.lockType ?? ''}|${e.lockMode ?? ''}|${e.firstObservedNanos}`;
}

export function LocksPage({ onSelectLease }: { onSelectLease: (leaseId: number) => void }) {
  const { locale, t } = useI18n();
  const { id } = useParams();
  const navigate = useNavigate();
  const query = useLocks(id);

  const layout = useMemo(() => {
    const data = query.data;
    if (!data || data.nodes.length === 0) return null;
    const nodeMap = new Map<string, LockNode>();
    data.nodes.forEach((n) => nodeMap.set(n.nodeId, n));

    // Topological depth from root blockers (depth 0 = rightmost root blocker, higher = further left waiter).
    // Bounded relaxation handles chains (Lease#3 -> Lease#2 -> Lease#1) and deadlock cycles safely.
    const depth = new Map<string, number>();
    data.nodes.forEach((n) => depth.set(n.nodeId, 0));
    const maxIters = Math.max(1, data.nodes.length);
    for (let iter = 0; iter < maxIters; iter++) {
      let changed = false;
      for (const e of data.edges) {
        if (e.waiterNodeId === e.blockerNodeId) continue;
        const blockerD = depth.get(e.blockerNodeId) ?? 0;
        const waiterD = depth.get(e.waiterNodeId) ?? 0;
        const nextD = Math.min(maxIters, blockerD + 1);
        if (nextD > waiterD) {
          depth.set(e.waiterNodeId, nextD);
          changed = true;
        }
      }
      if (!changed) break;
    }

    const maxDepth = Math.max(...depth.values(), 1);
    const colCount = maxDepth + 1;
    const columns = new Map<number, LockNode[]>();
    for (const n of data.nodes) {
      const colIdx = maxDepth - (depth.get(n.nodeId) ?? 0);
      const bucket = columns.get(colIdx) ?? [];
      bucket.push(n);
      columns.set(colIdx, bucket);
    }

    let maxRows = 1;
    columns.forEach((list) => {
      list.sort((a, b) => (a.leaseId ?? a.mysqlConnectionId) - (b.leaseId ?? b.mysqlConnectionId));
      if (list.length > maxRows) maxRows = list.length;
    });

    const width = Math.max(760, PAD_X * 2 + colCount * NODE_W + (colCount - 1) * COL_GAP);
    const hasLongSpan = colCount >= 3;
    const height = Math.max(hasLongSpan ? 228 : 180, PAD_Y * 2 + (maxRows - 1) * ROW_GAP + NODE_H + (hasLongSpan ? 36 : 0));
    const pos = new Map<string, { x: number; y: number }>();

    const usableW = width - PAD_X * 2 - NODE_W;
    columns.forEach((list, colIdx) => {
      const cx =
        colCount === 1
          ? width / 2
          : PAD_X + NODE_W / 2 + (usableW * colIdx) / (colCount - 1);
      const colSpanH = (list.length - 1) * ROW_GAP;
      const centerY = hasLongSpan ? (height - 32) / 2 : height / 2;
      const startY = centerY - colSpanH / 2;
      list.forEach((n, rowIdx) => {
        pos.set(n.nodeId, { x: cx, y: startY + rowIdx * ROW_GAP });
      });
    });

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

    return { width, height, pos, nodeMap, edgeOffsets };
  }, [query.data]);

  if (query.isLoading) return <div className="empty-state">{t.loading}</div>;
  if (query.error) return <ErrorBanner error={query.error} />;
  const data = query.data;
  if (!data) return <div className="empty-state">{t.noLocksMsg}</div>;

  const cap = id ? encodeURIComponent(id) : '';
  const maxSamples = Math.max(...data.edges.map((e) => e.observedSamples), 1);
  const rootBlockers = new Set(data.rootBlockerNodeIds ?? []);
  const deadlocks = data.deadlockCycles ?? [];

  return (
    <>
      <div className="page-header">
        <h1 className="page-title">{locale === 'ko' ? '락 경합' : 'Lock Contention'}</h1>
      </div>

      {deadlocks.length > 0 && (
        <div className="banner banner-error">
          <span>
            <strong>{locale === 'ko' ? '동일 표본 내 데드락 후보:' : 'Possible deadlock in a single poll:'}</strong>{' '}
            {deadlocks.map((c) => [...c, c[0]].join(' → ')).join(' | ')}
          </span>
        </div>
      )}

      <div className="meta-strip">
        <span className="meta-strip-item">
          <span className="meta-strip-label">{t.kpiLockPolling}</span>
          <strong className="mono">
            {data.polling.enabled ? `${data.polling.configuredIntervalMs ?? 50}ms` : t.disabled}
          </strong>
        </span>
        <span className="meta-strip-item">
          <span className="meta-strip-label">{t.kpiPollSamples}</span>
          <strong className="mono-num">{data.polling.sampleCount}</strong>
          {data.polling.failedSampleCount > 0 && (
            <span style={{ color: 'var(--status-error)' }}>
              ({t.failedSamplesSub(data.polling.failedSampleCount)})
            </span>
          )}
        </span>
        <span className="meta-strip-item">
          <span className="meta-strip-label">POLL_GAP</span>
          <strong
            className="mono-num"
            style={{ color: data.polling.pollGaps.length > 0 ? 'var(--status-warn)' : undefined }}
          >
            {data.polling.pollGaps.length}
          </strong>
          {data.polling.pollGaps.length > 0 && (
            <span className="mono-num" style={{ color: 'var(--status-warn)', fontSize: 11 }}>
              (
              {data.polling.pollGaps
                .slice(0, 3)
                .map((g) => `${formatNanosAsMs(g.fromNanos, 0)}→${formatNanosAsMs(g.toNanos, 0)}`)
                .join(', ')}
              )
            </span>
          )}
        </span>
        <span className="meta-strip-item">
          <span className="meta-strip-label">{t.kpiAggEdges}</span>
          <strong className="mono-num">
            {data.edges.length} ({t.nodesSub(data.nodes.length)})
          </strong>
        </span>
      </div>

      <div className="card">
        <div className="card-title">
          <span>{t.lockGraphTitle}</span>
          <span style={{ fontSize: 11, fontWeight: 400, color: 'var(--text-muted)' }}>
            {locale === 'ko'
              ? '좌측 Waiter → 우측 Blocker · 노드 클릭 시 상세 열기'
              : 'Waiter (left) → Blocker (right) · Click node to inspect'}
          </span>
        </div>

        {!layout || data.edges.length === 0 ? (
          <div className="empty-state">{t.noLocksMsg}</div>
        ) : (
          <svg
            viewBox={`0 0 ${layout.width} ${layout.height}`}
            width="100%"
            role="img"
            aria-label={t.lockGraphTitle}
            style={{ maxHeight: 380, background: 'var(--bg-canvas)', borderRadius: 8, display: 'block' }}
          >
            <defs>
              <marker
                id="lock-arrow"
                markerUnits="userSpaceOnUse"
                markerWidth="10"
                markerHeight="8"
                refX="9"
                refY="4"
                orient="auto"
              >
                <polygon points="0 0, 10 4, 0 8" fill="var(--cat-lock)" />
              </marker>
            </defs>

            {data.edges.map((e) => {
              const key = edgeKey(e);
              const from = layout.pos.get(e.waiterNodeId);
              const to = layout.pos.get(e.blockerNodeId);
              if (!from || !to) return null;

              const strokeW = 1.5 + (e.observedSamples / maxSamples) * 2.5;
              const ambiguous =
                e.waiterMappingStatus === 'AMBIGUOUS' || e.blockerMappingStatus === 'AMBIGUOUS';

              const meta = layout.edgeOffsets.get(key) ?? { slot: 0, total: 1 };
              const spread = (meta.slot - (meta.total - 1) / 2) * 32;

              let pathD: string;
              let labelX: number;
              let labelY: number;

              const sameCol = Math.abs(from.x - to.x) < 1;
              if (sameCol) {
                const ax = from.x + NODE_W / 2;
                const ay = from.y;
                const bx = to.x + NODE_W / 2;
                const by = to.y;
                const cx = Math.min(layout.width - 24, ax + 56 + Math.abs(spread));
                const cy = (ay + by) / 2;
                pathD = `M ${ax} ${ay} Q ${cx} ${cy} ${bx} ${by}`;
                labelX = 0.25 * ax + 0.5 * cx + 0.25 * bx;
                labelY = 0.25 * ay + 0.5 * cy + 0.25 * by;
              } else {
                const dir = to.x > from.x ? 1 : -1;
                const x1 = from.x + dir * (NODE_W / 2);
                const y1 = from.y;
                const x2 = to.x - dir * (NODE_W / 2 + 3);
                const y2 = to.y;
                // Curve long-span edges cleanly below middle column nodes (midpoint y = y1 + arch/2 = y1 + 58)
                const isLongSpan = Math.abs(to.x - from.x) > NODE_W + COL_GAP * 1.3;
                const arch = isLongSpan && Math.abs(y1 - y2) < 12 ? 116 : spread;
                const cx = (x1 + x2) / 2;
                const cy = (y1 + y2) / 2 + arch;
                pathD = `M ${x1} ${y1} Q ${cx} ${cy} ${x2} ${y2}`;
                labelX = 0.25 * x1 + 0.5 * cx + 0.25 * x2;
                labelY = 0.25 * y1 + 0.5 * cy + 0.25 * y2;
              }

              const edgeText = `${e.lockTable ?? 'lock'}.${e.lockIndex ?? '*'} (${e.observedSamples}x)`;
              const pillW = Math.max(76, edgeText.length * 6.4 + 14);
              const clampedLabelX = Math.max(pillW / 2 + 8, Math.min(layout.width - pillW / 2 - 8, labelX));
              const clampedLabelY = Math.max(14, Math.min(layout.height - 14, labelY));

              return (
                <g key={key}>
                  <path
                    d={pathD}
                    fill="none"
                    stroke="var(--cat-lock)"
                    strokeWidth={strokeW}
                    strokeDasharray={ambiguous ? '5 4' : undefined}
                    markerEnd="url(#lock-arrow)"
                    opacity={0.85}
                  />
                  <rect
                    x={clampedLabelX - pillW / 2}
                    y={clampedLabelY - 9}
                    width={pillW}
                    height={18}
                    rx={4}
                    fill="var(--bg-canvas)"
                    stroke="var(--border-subtle)"
                    strokeWidth={1}
                  />
                  <text
                    x={clampedLabelX}
                    y={clampedLabelY + 3.5}
                    textAnchor="middle"
                    fill="var(--text-secondary)"
                    fontSize="10"
                    fontFamily="var(--font-mono)"
                  >
                    {edgeText}
                  </text>
                </g>
              );
            })}

            {data.nodes.map((n) => {
              const p = layout.pos.get(n.nodeId);
              if (!p) return null;
              const isExternal = n.kind === 'EXTERNAL_SESSION';
              const isRootBlocker = rootBlockers.has(n.nodeId);
              const stroke = isRootBlocker
                ? 'var(--cat-lock)'
                : isExternal
                  ? 'var(--cat-residual)'
                  : n.kind === 'AMBIGUOUS_SESSION'
                    ? 'var(--cat-wait)'
                    : 'var(--border-strong)';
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
                      ? `Lease #${n.leaseId}${isRootBlocker ? ' (Root Blocker)' : ''}`
                      : `Conn #${n.mysqlConnectionId} (${n.kind})`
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
                    rx={8}
                    fill="var(--bg-surface)"
                    stroke={stroke}
                    strokeWidth={isRootBlocker ? 2 : 1.4}
                    strokeDasharray={isExternal ? '4 3' : undefined}
                  />
                  <text
                    x={12}
                    y={21}
                    fill="var(--text-primary)"
                    fontSize="12"
                    fontWeight="700"
                    fontFamily="var(--font-mono)"
                  >
                    {n.leaseId !== null ? `Lease #${n.leaseId}` : `Conn #${n.mysqlConnectionId}`}
                  </text>
                  {isRootBlocker && (
                    <g transform={`translate(${NODE_W - 84}, 7)`}>
                      <rect
                        width={74}
                        height={16}
                        rx={4}
                        fill="rgba(248, 113, 113, 0.16)"
                        stroke="rgba(248, 113, 113, 0.5)"
                        strokeWidth={0.8}
                      />
                      <text
                        x={37}
                        y={11.5}
                        textAnchor="middle"
                        fill="var(--cat-lock)"
                        fontSize="8.5"
                        fontWeight="700"
                        fontFamily="var(--font-mono)"
                      >
                        ROOT BLOCKER
                      </text>
                    </g>
                  )}
                  <text
                    x={12}
                    y={37}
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

      {data.edges.length > 0 && (
        <div className="card">
          <div className="card-title">{t.lockTableTitle}</div>
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>{t.colWaiter}</th>
                  <th>{t.colBlocker}</th>
                  <th>{t.colLockTarget}</th>
                  <th>{t.colSamples}</th>
                  <th>{t.colObservedWin}</th>
                  <th style={{ textAlign: 'right' }}>{t.colActions}</th>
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
                        {e.lockTable ?? '—'}.{e.lockIndex ?? '—'} · {e.lockMode ?? e.lockType ?? ''}
                      </td>
                      <td className="mono-num">{e.observedSamples}</td>
                      <td className="mono-num">
                        {formatNanosAsMs(e.firstObservedNanos)} → {formatNanosAsMs(e.lastObservedNanos)}
                      </td>
                      <td style={{ textAlign: 'right' }}>
                        <button
                          className="btn btn-sm"
                          onClick={() => {
                            const pad = 200_000_000;
                            const from = Math.max(0, e.firstObservedNanos - pad);
                            const to = e.lastObservedNanos + pad;
                            navigate(`/captures/${cap}/timeline?fromNanos=${from}&toNanos=${to}`);
                          }}
                        >
                          {t.jumpTimeline}
                        </button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        </div>
      )}
    </>
  );
}
