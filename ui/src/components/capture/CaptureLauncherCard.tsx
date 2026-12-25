import { useState } from 'react';
import { Info, Play, Radio, Square } from 'lucide-react';
import type { StartCapturePayload } from '../../api/client';
import { useI18n } from '../../i18n';

export function CaptureLauncherCard({
  connected,
  isCapturing,
  starting,
  stopping,
  onStart,
  onStop,
}: {
  connected: boolean;
  isCapturing: boolean;
  starting: boolean;
  stopping: boolean;
  onStart: (payload: StartCapturePayload) => void;
  onStop: () => void;
}) {
  const { t } = useI18n();
  const [label, setLabel] = useState('checkout-load');
  const [tagsInput, setTagsInput] = useState('k6,baseline');
  const [durationPreset, setDurationPreset] = useState<string>('30');
  const [sqlMode, setSqlMode] = useState<'NORMALIZED' | 'HASH_ONLY' | 'OFF'>('NORMALIZED');
  const [lockEnabled, setLockEnabled] = useState(true);
  const [lockIntervalDraft, setLockIntervalDraft] = useState('50');

  const commitLockInterval = (): number => {
    const parsed = Number.parseInt(lockIntervalDraft, 10);
    const clamped = Number.isFinite(parsed) ? Math.min(500, Math.max(20, parsed)) : 50;
    setLockIntervalDraft(String(clamped));
    return clamped;
  };

  const handleStart = () => {
    const intervalMs = commitLockInterval();
    onStart({
      label: label.trim() || 'capture',
      tags: tagsInput
        .split(',')
        .map((tag) => tag.trim())
        .filter(Boolean),
      durationSeconds: durationPreset === 'manual' ? null : Number(durationPreset),
      sqlFingerprintMode: sqlMode,
      lockPolling: { enabled: lockEnabled, intervalMs },
    });
  };

  return (
    <div className="card">
      <div className="card-title">
        <span style={{ display: 'inline-flex', alignItems: 'center', gap: 7 }}>
          <Radio size={15} style={{ color: 'var(--accent-primary)' }} />
          {t.launcherTitle}
        </span>
      </div>

      <div className="form-grid">
        <div className="field">
          <label htmlFor="cap-label">{t.labelField}</label>
          <input
            id="cap-label"
            className="input"
            value={label}
            onChange={(e) => setLabel(e.target.value)}
          />
        </div>
        <div className="field">
          <label htmlFor="cap-tags">{t.tagsField}</label>
          <input
            id="cap-tags"
            className="input"
            value={tagsInput}
            onChange={(e) => setTagsInput(e.target.value)}
          />
        </div>
        <div className="field">
          <label htmlFor="cap-duration">{t.durationField}</label>
          <select
            id="cap-duration"
            className="select"
            value={durationPreset}
            onChange={(e) => setDurationPreset(e.target.value)}
          >
            <option value="30">{t.dur30}</option>
            <option value="60">{t.dur60}</option>
            <option value="120">{t.dur120}</option>
            <option value="manual">{t.durManual}</option>
          </select>
        </div>
        <div className="field">
          <label htmlFor="cap-sql-mode">{t.sqlModeField}</label>
          <select
            id="cap-sql-mode"
            className="select"
            value={sqlMode}
            onChange={(e) => setSqlMode(e.target.value as 'NORMALIZED' | 'HASH_ONLY' | 'OFF')}
          >
            <option value="NORMALIZED">{t.sqlModeNorm}</option>
            <option value="HASH_ONLY">{t.sqlModeHash}</option>
            <option value="OFF">{t.sqlModeOff}</option>
          </select>
        </div>
        <div className="field">
          <label htmlFor="cap-lock-interval">{t.lockPollField}</label>
          <div className="lock-poll-control">
            <input
              type="checkbox"
              checked={lockEnabled}
              onChange={(e) => setLockEnabled(e.target.checked)}
              aria-label={t.lockPollField}
            />
            <input
              id="cap-lock-interval"
              type="number"
              min={20}
              max={500}
              className="input mono-num"
              value={lockIntervalDraft}
              onChange={(e) => setLockIntervalDraft(e.target.value)}
              onBlur={commitLockInterval}
              disabled={!lockEnabled}
            />
            <span className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
              ms
            </span>
          </div>
        </div>
      </div>

      <div className="card-footer">
        <span className="helper-hint">
          <Info size={13} />
          {connected ? t.launcherReadyHint : t.launcherOfflineHint}
        </span>

        {isCapturing ? (
          <button className="btn btn-danger" onClick={onStop} disabled={stopping}>
            <Square size={13} /> {t.stopAndAnalyzeBtn}
          </button>
        ) : (
          <button
            className="btn btn-primary"
            onClick={handleStart}
            disabled={!connected || starting}
            title={connected ? t.startCaptureBtn : t.launcherOfflineHint}
          >
            <Play size={13} /> {t.startCaptureBtn}
          </button>
        )}
      </div>
    </div>
  );
}
