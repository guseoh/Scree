import { useEffect, useState } from 'react';
import { Copy, RefreshCw } from 'lucide-react';
import { useI18n } from '../../i18n';
import type { TargetStatusResponse } from '../../types/scree';

const SPRING_SETUP_SNIPPET = `# application-scree.properties
scree.control.enabled=true
scree.captures.dir=\${user.home}/.scree/captures
scree.lock-polling.enabled=true`;

export function TargetConfigCard({
  target,
  saving,
  onSave,
  onCopySnippet,
}: {
  target?: TargetStatusResponse;
  saving: boolean;
  onSave: (controlBaseUrl: string) => void;
  onCopySnippet: (snippet: string) => void;
}) {
  const { locale, t } = useI18n();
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
    <div className="control-drawer">
      <div className="toolbar">
        <input
          className="input mono"
          style={{ flex: 1, minWidth: 240 }}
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
          <RefreshCw size={12} />
          {saving ? t.testingConn : t.saveAndTest}
        </button>
      </div>

      {target?.connected ? (
        <div className="meta-strip" style={{ background: 'var(--bg-canvas)' }}>
          <span className="meta-strip-item">
            <span className="meta-strip-label">{t.stateLabel}</span>
            <strong className="mono">{target.status?.state ?? 'IDLE'}</strong>
          </span>
          <span className="meta-strip-item">
            <span className="meta-strip-label">{t.poolLabel}</span>
            <strong className="mono">{target.status?.poolName ?? '—'}</strong>
          </span>
          <span className="meta-strip-item">
            <span className="meta-strip-label">{t.activeMaxLabel}</span>
            <strong className="mono-num">
              {target.status?.activeConnections ?? '—'} / {target.status?.maxPoolSize ?? '—'}
            </strong>
          </span>
          <span className="meta-strip-item">
            <span className="meta-strip-label">{t.pendingThreadsLabel}</span>
            <strong className="mono-num">{target.status?.pendingThreads ?? '—'}</strong>
          </span>
        </div>
      ) : (
        <div className="code-snippet-wrap">
          <div className="code-snippet-head">
            <span>
              {locale === 'ko'
                ? 'Spring Boot 로컬 프로파일 설정 (scree-spring-boot-starter)'
                : 'Spring Boot local profile setup (scree-spring-boot-starter)'}
            </span>
            <button className="btn btn-sm" onClick={() => onCopySnippet(SPRING_SETUP_SNIPPET)}>
              <Copy size={11} /> {t.copySnippet}
            </button>
          </div>
          <pre className="code-snippet">{SPRING_SETUP_SNIPPET}</pre>
          {target?.error && (
            <div className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
              {target.error}
            </div>
          )}
        </div>
      )}
    </div>
  );
}
