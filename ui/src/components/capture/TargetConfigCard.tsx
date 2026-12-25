import { useEffect, useState } from 'react';
import { Plug, RefreshCw } from 'lucide-react';
import { useI18n } from '../../i18n';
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
  const { t } = useI18n();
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
        <span style={{ display: 'inline-flex', alignItems: 'center', gap: 7 }}>
          <Plug size={15} style={{ color: 'var(--accent-primary)' }} />
          {t.targetCardTitle}
        </span>
        <span className={`badge ${target?.connected ? 'badge-ok' : 'badge-warn'}`}>
          <span
            className="dot"
            style={{ background: target?.connected ? 'var(--status-live)' : 'var(--status-warn)' }}
          />
          {target?.connected
            ? t.connectedWith(target.status?.appName ?? 'spring-boot-app')
            : t.disconnectedBadge}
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
          onKeyDown={(e) => {
            if (e.key === 'Enter') handleSave();
          }}
          aria-label="Target control base URL"
          placeholder={t.targetUrlPlaceholder}
        />
        <button className="btn" onClick={handleSave} disabled={saving || !controlUrlDraft.trim()}>
          <RefreshCw size={13} />
          {saving ? t.testingConn : t.saveAndTest}
        </button>
      </div>

      {target?.connected ? (
        <div className="grid-kpis" style={{ gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))' }}>
          <div className="kpi-card subtle">
            <span className="kpi-label">{t.stateLabel}</span>
            <span className="kpi-value" style={{ fontSize: 15 }}>
              {target.status?.state ?? 'IDLE'}
            </span>
          </div>
          <div className="kpi-card subtle">
            <span className="kpi-label">{t.poolLabel}</span>
            <span className="kpi-value" style={{ fontSize: 15 }}>
              {target.status?.poolName ?? '—'}
            </span>
          </div>
          <div className="kpi-card subtle">
            <span className="kpi-label">{t.activeMaxLabel}</span>
            <span className="kpi-value" style={{ fontSize: 15 }}>
              {`${target.status?.activeConnections ?? '—'} / ${target.status?.maxPoolSize ?? '—'}`}
            </span>
          </div>
          <div className="kpi-card subtle">
            <span className="kpi-label">{t.pendingThreadsLabel}</span>
            <span className="kpi-value" style={{ fontSize: 15 }}>
              {target.status?.pendingThreads ?? '—'}
            </span>
          </div>
        </div>
      ) : (
        <div className="banner banner-info" style={{ fontSize: 12 }}>
          <span>
            {t.offlineHelp}
            {target?.error && (
              <span className="mono" style={{ display: 'block', marginTop: 4, color: 'var(--text-muted)', fontSize: 11 }}>
                {target.error}
              </span>
            )}
          </span>
        </div>
      )}
    </div>
  );
}
