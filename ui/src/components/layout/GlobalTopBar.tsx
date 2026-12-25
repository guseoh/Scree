import { Activity, Download, Languages, Moon, Play, Square, Sun } from 'lucide-react';
import { api } from '../../api/client';
import { useI18n } from '../../i18n';
import type { CaptureSummary, TargetStatusResponse } from '../../types/scree';
import { CompletenessBadge } from '../common/CommonBadges';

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
  const activeCapture = captures.find((c) => c.captureId === activeCaptureId);
  const connected = targetStatus?.connected ?? false;
  const activeInfo = targetStatus?.status?.currentCapture;
  const exportDisabled = !activeCaptureId || isLiveCaptureActive;

  return (
    <header className="top-bar">
      <div className="top-bar-group">
        <button
          type="button"
          className="brand"
          onClick={onGoHome}
          style={{ background: 'none', border: 'none', padding: 0 }}
        >
          <span className="brand-mark">
            <Activity size={15} />
          </span>
          <span>Scree</span>
          <span className="brand-sub">{t.brandTagline}</span>
        </button>

        <select
          className="select select-compact"
          style={{ maxWidth: 270, minWidth: 165 }}
          value={activeCaptureId ?? ''}
          onChange={(e) => {
            if (e.target.value) onSelectCapture(e.target.value);
          }}
          aria-label={t.selectCapturePlaceholder}
        >
          <option value="" disabled>
            {captures.length === 0 ? t.noCapturesOption : t.selectCapturePlaceholder}
          </option>
          {captures.map((c) => (
            <option key={c.captureId} value={c.captureId}>
              {c.label} ({c.captureId.slice(0, 15)})
            </option>
          ))}
        </select>

        {activeCapture && (
          <CompletenessBadge status={activeCapture.status} completeness={activeCapture.completeness} />
        )}
      </div>

      <div className="top-bar-group">
        <button
          type="button"
          onClick={onGoHome}
          className={`badge ${connected ? 'badge-ok' : 'badge-muted'}`}
          style={{ cursor: 'pointer' }}
          title={connected ? t.targetConnected : t.offlineHelp}
        >
          <span
            className="dot"
            style={{ background: connected ? 'var(--status-live)' : 'var(--text-muted)' }}
          />
          {connected ? t.targetConnected : t.targetDisconnected}
        </button>

        {isCapturing && activeInfo && (
          <span className="badge badge-live mono-num">
            {(activeInfo.elapsedMs / 1000).toFixed(1)}s · {activeInfo.observedEvents} ev
            {activeInfo.droppedEvents > 0 ? ` · ${activeInfo.droppedEvents} drop` : ''}
          </span>
        )}

        {isCapturing ? (
          <button className="btn btn-danger btn-sm" onClick={onQuickStop} disabled={busy}>
            <Square size={12} /> {t.stop}
          </button>
        ) : (
          <button
            className="btn btn-primary btn-sm"
            onClick={onQuickStart}
            disabled={!connected || busy}
            title={connected ? t.quickStart : t.launcherOfflineHint}
          >
            <Play size={12} /> {t.quickStart}
          </button>
        )}

        {activeCaptureId &&
          (exportDisabled ? (
            <button
              className="btn btn-sm"
              disabled
              title={t.perfettoUnavailable}
              aria-label={t.perfettoUnavailable}
            >
              <Download size={12} /> {t.perfettoExport}
            </button>
          ) : (
            <a
              className="btn btn-sm"
              href={api.perfettoUrl(activeCaptureId)}
              download
              title={t.perfettoTooltip}
            >
              <Download size={12} /> {t.perfettoExport}
            </a>
          ))}

        <button
          className="btn btn-sm"
          onClick={toggleLocale}
          title={t.switchLangTitle}
          aria-label={t.switchLangTitle}
        >
          <Languages size={13} />
          <span>{locale === 'ko' ? '한/EN' : 'EN/한'}</span>
        </button>

        <button
          className="btn btn-sm"
          onClick={onToggleTheme}
          title={theme === 'dark' ? t.switchToLight : t.switchToDark}
          aria-label={theme === 'dark' ? t.switchToLight : t.switchToDark}
        >
          {theme === 'dark' ? <Sun size={13} /> : <Moon size={13} />}
        </button>
      </div>
    </header>
  );
}
