import { Activity, Download, Languages, Moon, Play, Square, Sun } from 'lucide-react';
import { api } from '../../api/client';
import { useI18n } from '../../i18n';
import type { CaptureSummary, TargetStatusResponse } from '../../types/scree';

export function GlobalTopBar({
  captures,
  activeCaptureId,
  onSelectCapture,
  onGoHome,
  targetStatus,
  isCapturing,
  isLiveCaptureActive = false,
  onQuickStart,
  onQuickStop,
  busy,
  theme,
  onToggleTheme,
}: {
  captures: CaptureSummary[];
  activeCaptureId?: string;
  onSelectCapture: (id: string) => void;
  onGoHome: () => void;
  targetStatus?: TargetStatusResponse;
  isCapturing: boolean;
  isLiveCaptureActive?: boolean;
  onQuickStart: () => void;
  onQuickStop: () => void;
  busy: boolean;
  theme: 'dark' | 'light';
  onToggleTheme: () => void;
}) {
  const { locale, toggleLocale, t } = useI18n();
  const connected = targetStatus?.connected ?? false;
  const activeInfo = targetStatus?.status?.currentCapture;
  const exportDisabled = !activeCaptureId || isLiveCaptureActive;

  return (
    <header className="top-bar">
      <div className="top-bar-group">
        <button type="button" className="brand" onClick={onGoHome}>
          <span className="brand-mark">
            <Activity size={13} />
          </span>
          <span>Scree</span>
        </button>

        {captures.length > 0 && (
          <select
            className="select select-compact"
            style={{ maxWidth: 280, minWidth: 180 }}
            value={activeCaptureId ?? ''}
            onChange={(e) => {
              if (e.target.value) onSelectCapture(e.target.value);
            }}
            aria-label={t.selectCapturePlaceholder}
          >
            <option value="" disabled>
              {t.selectCapturePlaceholder}
            </option>
            {captures.map((c) => (
              <option key={c.captureId} value={c.captureId}>
                {c.label}
              </option>
            ))}
          </select>
        )}
      </div>

      <div className="top-bar-group">
        {isCapturing && activeInfo ? (
          <>
            <span className="badge badge-live mono-num">
              <span className="dot dot-pulse" style={{ background: 'var(--status-live)' }} />
              {(activeInfo.elapsedMs / 1000).toFixed(1)}s · {activeInfo.observedEvents} ev
            </span>
            <button className="btn btn-danger btn-sm" onClick={onQuickStop} disabled={busy}>
              <Square size={11} /> {t.stop}
            </button>
          </>
        ) : (
          <>
            <button
              type="button"
              onClick={onGoHome}
              className="btn btn-ghost btn-sm"
              title={connected ? t.targetConnected : t.offlineHelp}
            >
              <span
                className="dot"
                style={{ background: connected ? 'var(--status-live)' : 'var(--text-muted)' }}
              />
              <span>{connected ? t.targetConnected : t.targetDisconnected}</span>
            </button>

            {connected && (
              <button className="btn btn-primary btn-sm" onClick={onQuickStart} disabled={busy}>
                <Play size={11} /> {t.quickStart}
              </button>
            )}
          </>
        )}

        {activeCaptureId && !exportDisabled && (
          <a
            className="btn btn-ghost btn-sm"
            href={api.perfettoUrl(activeCaptureId)}
            download
            title={t.perfettoTooltip}
          >
            <Download size={13} /> {t.perfettoExport}
          </a>
        )}

        <button
          className="btn btn-ghost btn-sm"
          onClick={toggleLocale}
          title={t.switchLangTitle}
          aria-label={t.switchLangTitle}
        >
          <Languages size={13} />
          <span>{locale === 'ko' ? '한' : 'EN'}</span>
        </button>

        <button
          className="btn btn-ghost btn-icon"
          onClick={onToggleTheme}
          title={theme === 'dark' ? t.switchToLight : t.switchToDark}
          aria-label={theme === 'dark' ? t.switchToLight : t.switchToDark}
        >
          {theme === 'dark' ? <Sun size={14} /> : <Moon size={14} />}
        </button>
      </div>
    </header>
  );
}
