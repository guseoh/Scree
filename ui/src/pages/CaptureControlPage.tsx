import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { Edit2, ExternalLink, Play, RefreshCw, Square, Trash2 } from 'lucide-react';
import { Link, useNavigate } from 'react-router-dom';
import { api } from '../api/client';
import { useCaptures, useTargetStatus } from '../api/queries';
import { CompletenessBadge, ErrorBanner, LiveAlertFeed } from '../components/common/CommonBadges';
import { formatDurationNanos } from '../components/common/format';
import { LiveKpiStrip } from '../components/layout/LiveKpiStrip';
import { TimelineCanvas } from '../components/timeline/TimelineCanvas';
import type { CaptureSummary } from '../types/scree';
import type { LiveStreamResult } from '../ws/useLiveCaptureStream';

export function CaptureControlPage({
  activeCaptureId,
  onSelectCapture,
  onOpenLease,
  liveStream,
}: {
  activeCaptureId?: string;
  onSelectCapture: (id: string) => void;
  onOpenLease: (leaseId: number) => void;
  liveStream: LiveStreamResult;
}) {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const targetQuery = useTargetStatus(2000);
  const [labelFilter, setLabelFilter] = useState('');
  const [tagFilter, setTagFilter] = useState('');
  const capturesQuery = useCaptures(labelFilter.trim() || undefined, tagFilter.trim() || undefined);

  const [controlUrlDraft, setControlUrlDraft] = useState('http://127.0.0.1:8080/internal/scree');
  const [label, setLabel] = useState('checkout-load');
  const [tagsInput, setTagsInput] = useState('k6,baseline');
  const [durationPreset, setDurationPreset] = useState<string>('30');
  const [sqlMode, setSqlMode] = useState<'NORMALIZED' | 'HASH_ONLY' | 'OFF'>('NORMALIZED');
  const [lockEnabled, setLockEnabled] = useState(true);
  const [lockIntervalMs, setLockIntervalMs] = useState(50);
  const [compareIds, setCompareIds] = useState<string[]>([]);
  const [editing, setEditing] = useState<{ id: string; label: string; tags: string } | null>(null);
  const [error, setError] = useState<unknown>(null);

  const target = targetQuery.data;
  const isCapturing = target?.status?.state === 'CAPTURING';
  const liveCapId = target?.status?.currentCapture?.captureId;

  const updateTargetMutation = useMutation({
    mutationFn: () => api.updateTargetConfig(controlUrlDraft),
    onSuccess: () => {
      setError(null);
      void queryClient.invalidateQueries({ queryKey: ['target-status'] });
    },
    onError: setError,
  });

  const startMutation = useMutation({
    mutationFn: () =>
      api.startCapture({
        label: label.trim() || 'capture',
        tags: tagsInput
          .split(',')
          .map((t) => t.trim())
          .filter(Boolean),
        durationSeconds: durationPreset === 'manual' ? null : Number(durationPreset),
        sqlFingerprintMode: sqlMode,
        lockPolling: { enabled: lockEnabled, intervalMs: lockIntervalMs },
      }),
    onSuccess: (res) => {
      setError(null);
      onSelectCapture(res.captureId);
      void queryClient.invalidateQueries({ queryKey: ['target-status'] });
      void queryClient.invalidateQueries({ queryKey: ['captures'] });
    },
    onError: setError,
  });

  const stopMutation = useMutation({
    mutationFn: api.stopCapture,
    onSuccess: () => {
      setError(null);
      void queryClient.invalidateQueries({ queryKey: ['target-status'] });
      void queryClient.invalidateQueries({ queryKey: ['captures'] });
      if (activeCaptureId) {
        void queryClient.invalidateQueries({ queryKey: ['overview', activeCaptureId] });
      }
    },
    onError: setError,
  });

  const patchMutation = useMutation({
    mutationFn: (item: { id: string; label: string; tags: string }) =>
      api.patchCapture(item.id, {
        label: item.label.trim(),
        tags: item.tags
          .split(',')
          .map((t) => t.trim())
          .filter(Boolean),
      }),
    onSuccess: () => {
      setEditing(null);
      setError(null);
      void queryClient.invalidateQueries({ queryKey: ['captures'] });
    },
    onError: setError,
  });

  const deleteMutation = useMutation({
    mutationFn: api.deleteCapture,
    onSuccess: (_, deletedId) => {
      setCompareIds((prev) => prev.filter((id) => id !== deletedId));
      void queryClient.invalidateQueries({ queryKey: ['captures'] });
    },
    onError: setError,
  });

  const reindexMutation = useMutation({
    mutationFn: api.reindexCapture,
    onSuccess: (_, id) => {
      void queryClient.invalidateQueries({ queryKey: ['captures'] });
      void queryClient.invalidateQueries({ queryKey: ['overview', id] });
      void queryClient.invalidateQueries({ queryKey: ['timeline', id] });
    },
    onError: setError,
  });

  const toggleCompare = (id: string) => {
    setCompareIds((prev) => {
      if (prev.includes(id)) return prev.filter((x) => x !== id);
      if (prev.length >= 2) return [prev[1], id];
      return [...prev, id];
    });
  };

  const liveWindowEnd = Math.max(liveStream.maxOffsetNanos, 10_000_000_000);
  const liveWindowStart = Math.max(0, liveWindowEnd - 15_000_000_000);
  const captures: CaptureSummary[] = capturesQuery.data ?? [];

  return (
    <>
      <div className="page-header">
        <div>
          <h1 className="page-title">Capture Control & History</h1>
          <p className="page-subtitle">
            Control local Spring Boot capture sessions and inspect historical SQLite WAL runs.
          </p>
        </div>
        {compareIds.length === 2 && (
          <button
            className="btn btn-primary"
            onClick={() =>
              navigate(
                `/compare?base=${encodeURIComponent(compareIds[0])}&target=${encodeURIComponent(compareIds[1])}`,
              )
            }
          >
            Compare Selected (2)
          </button>
        )}
      </div>

      <ErrorBanner error={error} />

      <div className="card">
        <div className="card-title">
          <span>Target Application Connection</span>
          <span className={`badge ${target?.connected ? 'badge-ok' : 'badge-warn'}`}>
            {target?.connected ? `Connected · ${target.status?.appName ?? 'app'}` : 'Disconnected'}
          </span>
        </div>
        <div className="toolbar" style={{ marginBottom: 12 }}>
          <input
            className="input mono"
            style={{ flex: 1, minWidth: 260 }}
            value={controlUrlDraft}
            onChange={(e) => setControlUrlDraft(e.target.value)}
            placeholder="http://127.0.0.1:8080/internal/scree"
          />
          <button
            className="btn"
            onClick={() => updateTargetMutation.mutate()}
            disabled={updateTargetMutation.isPending}
          >
            Save & Test
          </button>
        </div>

        <div className="grid-kpis" style={{ gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))' }}>
          <div className="kpi-card">
            <span className="kpi-label">State</span>
            <span className="kpi-value" style={{ fontSize: 15 }}>
              {target?.status?.state ?? 'OFFLINE'}
            </span>
          </div>
          <div className="kpi-card">
            <span className="kpi-label">Pool</span>
            <span className="kpi-value" style={{ fontSize: 15 }}>
              {target?.status?.poolName ?? '—'}
            </span>
          </div>
          <div className="kpi-card">
            <span className="kpi-label">Active / Max</span>
            <span className="kpi-value" style={{ fontSize: 15 }}>
              {target?.status
                ? `${target.status.activeConnections ?? '—'} / ${target.status.maxPoolSize ?? '—'}`
                : '—'}
            </span>
          </div>
          <div className="kpi-card">
            <span className="kpi-label">Pending Threads</span>
            <span className="kpi-value" style={{ fontSize: 15 }}>
              {target?.status?.pendingThreads ?? '—'}
            </span>
          </div>
        </div>
        {!target?.connected && target?.error && (
          <div style={{ marginTop: 8, color: 'var(--text-muted)', fontSize: 11 }}>{target.error}</div>
        )}
      </div>

      <div className="card">
        <div className="card-title">New Capture Session</div>
        <div className="form-grid">
          <div className="field">
            <label htmlFor="cap-label">Label</label>
            <input
              id="cap-label"
              className="input"
              value={label}
              onChange={(e) => setLabel(e.target.value)}
            />
          </div>
          <div className="field">
            <label htmlFor="cap-tags">Tags (comma separated)</label>
            <input
              id="cap-tags"
              className="input"
              value={tagsInput}
              onChange={(e) => setTagsInput(e.target.value)}
            />
          </div>
          <div className="field">
            <label htmlFor="cap-duration">Auto-stop Duration</label>
            <select
              id="cap-duration"
              className="select"
              value={durationPreset}
              onChange={(e) => setDurationPreset(e.target.value)}
            >
              <option value="30">30 seconds</option>
              <option value="60">60 seconds</option>
              <option value="120">120 seconds</option>
              <option value="manual">Manual stop</option>
            </select>
          </div>
          <div className="field">
            <label htmlFor="cap-sql-mode">SQL Fingerprint Mode</label>
            <select
              id="cap-sql-mode"
              className="select"
              value={sqlMode}
              onChange={(e) => setSqlMode(e.target.value as 'NORMALIZED' | 'HASH_ONLY' | 'OFF')}
            >
              <option value="NORMALIZED">NORMALIZED (template + hash)</option>
              <option value="HASH_ONLY">HASH_ONLY</option>
              <option value="OFF">OFF</option>
            </select>
          </div>
          <div className="field">
            <label htmlFor="cap-lock-interval">MySQL Lock Poll (ms)</label>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <input
                type="checkbox"
                checked={lockEnabled}
                onChange={(e) => setLockEnabled(e.target.checked)}
                aria-label="Enable MySQL lock polling"
              />
              <input
                id="cap-lock-interval"
                type="number"
                min={20}
                max={500}
                className="input mono-num"
                style={{ width: 84 }}
                value={lockIntervalMs}
                onChange={(e) => setLockIntervalMs(Number(e.target.value) || 50)}
                disabled={!lockEnabled}
              />
            </div>
          </div>
          <div className="field">
            {isCapturing ? (
              <button
                className="btn btn-danger"
                onClick={() => stopMutation.mutate()}
                disabled={stopMutation.isPending}
              >
                <Square size={13} /> Stop & Analyze
              </button>
            ) : (
              <button
                className="btn btn-primary"
                onClick={() => startMutation.mutate()}
                disabled={!target?.connected || startMutation.isPending}
              >
                <Play size={13} /> Start Capture
              </button>
            )}
          </div>
        </div>
      </div>

      {isCapturing && liveCapId && (
        <>
          <LiveKpiStrip kpis={liveStream.kpis} connectionState={liveStream.connectionState} />
          <div className="card">
            <div className="card-title">
              <span>Live Mini Timeline ({liveCapId})</span>
              <Link to={`/captures/${encodeURIComponent(liveCapId)}/timeline`} className="btn btn-sm">
                <ExternalLink size={12} /> Full Timeline
              </Link>
            </div>
            <TimelineCanvas
              lanes={liveStream.lanes}
              failedAcquires={liveStream.failedAcquires}
              pollGaps={liveStream.pollGaps}
              fromNanos={liveWindowStart}
              toNanos={liveWindowEnd}
              height={220}
              onSelectLease={onOpenLease}
            />
          </div>
          <LiveAlertFeed alerts={liveStream.alerts} onClear={liveStream.clearAlerts} />
        </>
      )}

      <div className="card">
        <div className="card-title">
          <span>Capture History ({captures.length})</span>
          <div className="toolbar">
            <input
              className="input"
              placeholder="Filter label..."
              value={labelFilter}
              onChange={(e) => setLabelFilter(e.target.value)}
            />
            <input
              className="input"
              placeholder="Filter tag..."
              value={tagFilter}
              onChange={(e) => setTagFilter(e.target.value)}
            />
          </div>
        </div>

        {captures.length === 0 ? (
          <div className="empty-state">
            No captures recorded in local SQLite store yet. Start a capture above to begin profiling.
          </div>
        ) : (
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th style={{ width: 32 }}>Cmp</th>
                  <th>Label / ID</th>
                  <th>Status</th>
                  <th>Duration</th>
                  <th>Events (Drop)</th>
                  <th>Pool</th>
                  <th>SQL Mode</th>
                  <th>Actions</th>
                </tr>
              </thead>
              <tbody>
                {captures.map((c) => {
                  const isEditing = editing?.id === c.captureId;
                  return (
                    <tr key={c.captureId}>
                      <td>
                        <input
                          type="checkbox"
                          checked={compareIds.includes(c.captureId)}
                          onChange={() => toggleCompare(c.captureId)}
                          aria-label={`Select ${c.label} for compare`}
                        />
                      </td>
                      <td>
                        {isEditing ? (
                          <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                            <input
                              className="input"
                              value={editing.label}
                              onChange={(e) => setEditing({ ...editing, label: e.target.value })}
                            />
                            <input
                              className="input"
                              placeholder="tags"
                              value={editing.tags}
                              onChange={(e) => setEditing({ ...editing, tags: e.target.value })}
                            />
                            <button
                              className="btn btn-primary btn-sm"
                              onClick={() => patchMutation.mutate(editing)}
                            >
                              Save
                            </button>
                            <button className="btn btn-sm" onClick={() => setEditing(null)}>
                              Cancel
                            </button>
                          </div>
                        ) : (
                          <div>
                            <button
                              className="link-btn"
                              style={{ fontFamily: 'var(--font-sans)', fontWeight: 600 }}
                              onClick={() => {
                                onSelectCapture(c.captureId);
                                navigate(`/captures/${encodeURIComponent(c.captureId)}/overview`);
                              }}
                            >
                              {c.label}
                            </button>
                            <div className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                              {c.captureId}
                              {c.tags.length > 0 && ` · [${c.tags.join(', ')}]`}
                            </div>
                          </div>
                        )}
                      </td>
                      <td>
                        <CompletenessBadge status={c.status} completeness={c.completeness} />
                      </td>
                      <td className="mono-num">{formatDurationNanos(c.durationNanos)}</td>
                      <td className="mono-num">
                        {c.observedEvents.toLocaleString()}{' '}
                        <span style={{ color: c.droppedEvents > 0 ? 'var(--status-error)' : 'var(--text-muted)' }}>
                          ({c.droppedEvents})
                        </span>
                      </td>
                      <td className="mono">
                        {c.poolName ?? '—'} {c.maxPoolSize ? `(${c.maxPoolSize})` : ''}
                      </td>
                      <td>
                        <span className="badge badge-muted">{c.sqlFingerprintMode}</span>
                      </td>
                      <td>
                        <div style={{ display: 'flex', gap: 4 }}>
                          <button
                            className="btn btn-sm"
                            title="Edit label and tags"
                            onClick={() =>
                              setEditing({ id: c.captureId, label: c.label, tags: c.tags.join(', ') })
                            }
                          >
                            <Edit2 size={12} />
                          </button>
                          <button
                            className="btn btn-sm"
                            title="Reindex from events.jsonl"
                            onClick={() => reindexMutation.mutate(c.captureId)}
                          >
                            <RefreshCw size={12} />
                          </button>
                          <button
                            className="btn btn-danger btn-sm"
                            title="Delete capture"
                            onClick={() => {
                              if (window.confirm(`Delete capture "${c.label}" and its local events?`)) {
                                deleteMutation.mutate(c.captureId);
                              }
                            }}
                          >
                            <Trash2 size={12} />
                          </button>
                        </div>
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
  );
}
