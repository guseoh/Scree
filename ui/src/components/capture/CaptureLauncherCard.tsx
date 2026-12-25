import { useState } from 'react';
import { Play, Square } from 'lucide-react';
import type { StartCapturePayload } from '../../api/client';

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
        .map((t) => t.trim())
        .filter(Boolean),
      durationSeconds: durationPreset === 'manual' ? null : Number(durationPreset),
      sqlFingerprintMode: sqlMode,
      lockPolling: { enabled: lockEnabled, intervalMs },
    });
  };

  return (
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
              value={lockIntervalDraft}
              onChange={(e) => setLockIntervalDraft(e.target.value)}
              onBlur={commitLockInterval}
              disabled={!lockEnabled}
            />
          </div>
        </div>
        <div className="field">
          {isCapturing ? (
            <button className="btn btn-danger" onClick={onStop} disabled={stopping}>
              <Square size={13} /> Stop & Analyze
            </button>
          ) : (
            <button className="btn btn-primary" onClick={handleStart} disabled={!connected || starting}>
              <Play size={13} /> Start Capture
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
