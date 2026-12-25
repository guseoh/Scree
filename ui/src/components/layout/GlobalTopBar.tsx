import { Activity, Download, Moon, Play, Square, Sun } from 'lucide-react';
import { api } from '../../api/client';
import type { CaptureSummary, TargetStatusResponse } from '../../types/scree';
import { CompletenessBadge } from '../common/CommonBadges';

export function GlobalTopBar({
  captures,
  activeCaptureId,
  onSelectCapture,
  targetStatus,
  isCapturing,
  onQuickStart,
  onQuickStop,
  busy,
  theme,
  onToggleTheme,
}: {
  captures: CaptureSummary[];
  activeCaptureId?: string;
  onSelectCapture: (id: string) => void;
  targetStatus?: TargetStatusResponse;
  isCapturing: boolean;
  onQuickStart: () => void;
  onQuickStop: () => void;
  busy: boolean;
  theme: 'dark' | 'light';
  onToggleTheme: () => void;
}) {
  const activeCapture = captures.find((c) => c.captureId === activeCaptureId);
  const connected = targetStatus?.connected ?? false;
  const activeInfo = targetStatus?.status?.currentCapture;

  return (
    <header className="top-bar">
      <div className="top-bar-group">
        <div className="brand">
          <span className="brand-mark">
            <Activity size={14} />
          </span>
          <span>Scree</span>
        </div>

        <select
          className="select"
          style={{ maxWidth: 280 }}
          value={activeCaptureId ?? ''}
          onChange={(e) => {
            if (e.target.value) onSelectCapture(e.target.value);
          }}
          aria-label="Select capture"
        >
          <option value="" disabled>
            {captures.length === 0 ? 'No captures yet' : 'Select a capture...'}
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
        <span className={`badge ${connected ? 'badge-ok' : 'badge-muted'}`}>
          <span
            className="dot"
            style={{ background: connected ? 'var(--status-live)' : 'var(--text-muted)' }}
          />
          {connected ? 'Target Connected' : 'Target Disconnected'}
        </span>

        {isCapturing && activeInfo && (
          <span className="badge badge-live mono-num">
            {(activeInfo.elapsedMs / 1000).toFixed(1)}s · {activeInfo.observedEvents} ev
            {activeInfo.droppedEvents > 0 ? ` · ${activeInfo.droppedEvents} drop` : ''}
          </span>
        )}

        {isCapturing ? (
          <button className="btn btn-danger btn-sm" onClick={onQuickStop} disabled={busy}>
            <Square size={12} /> Stop
          </button>
        ) : (
          <button className="btn btn-primary btn-sm" onClick={onQuickStart} disabled={!connected || busy}>
            <Play size={12} /> Start
          </button>
        )}

        {activeCaptureId && (
          <a
            className="btn btn-sm"
            href={api.perfettoUrl(activeCaptureId)}
            download
            title="Export Perfetto Trace Event JSON"
          >
            <Download size={12} /> Perfetto
          </a>
        )}

        <button className="btn btn-sm" onClick={onToggleTheme} title="Toggle dark/light theme">
          {theme === 'dark' ? <Sun size={13} /> : <Moon size={13} />}
        </button>
      </div>
    </header>
  );
}
