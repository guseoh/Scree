import { useEffect, useState } from 'react';
import type { TargetStatusResponse } from '../../types/scree';

export function TargetConfigCard({
  target,
  saving,
  onSave,
}: {
  target?: TargetStatusResponse;
  saving: boolean;
  onSave: (controlBaseUrl: string) => void;
}) {
  const [controlUrlDraft, setControlUrlDraft] = useState('http://127.0.0.1:8080/internal/scree');
  const [isUrlDirty, setIsUrlDirty] = useState(false);

  useEffect(() => {
    if (!isUrlDirty && target?.controlBaseUrl) {
      setControlUrlDraft(target.controlBaseUrl);
    }
  }, [isUrlDirty, target?.controlBaseUrl]);

  const handleSave = () => {
    const trimmed = controlUrlDraft.trim();
    if (!trimmed) return;
    setIsUrlDirty(false);
    onSave(trimmed);
  };

  return (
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
          onChange={(e) => {
            setIsUrlDirty(true);
            setControlUrlDraft(e.target.value);
          }}
          aria-label="Target control base URL"
          placeholder="http://127.0.0.1:8080/internal/scree"
        />
        <button className="btn" onClick={handleSave} disabled={saving || !controlUrlDraft.trim()}>
          {saving ? 'Saving...' : 'Save & Test'}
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
  );
}
