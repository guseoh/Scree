import type { AttributionCategory } from '../../types/scree';

export const NANOS_PER_MS = 1_000_000;
export const NANOS_PER_SEC = 1_000_000_000;

export function formatMs(ms: number | null | undefined, digits = 2): string {
  if (ms === null || ms === undefined || Number.isNaN(ms)) return '—';
  return `${ms.toFixed(digits)} ms`;
}

export function formatNanosAsMs(nanos: number | null | undefined, digits = 2): string {
  if (nanos === null || nanos === undefined || Number.isNaN(nanos)) return '—';
  return `${(nanos / NANOS_PER_MS).toFixed(digits)} ms`;
}

export function formatDurationNanos(nanos: number | null | undefined): string {
  if (nanos === null || nanos === undefined || nanos <= 0) return '0 ms';
  if (nanos >= NANOS_PER_SEC) return `${(nanos / NANOS_PER_SEC).toFixed(2)} s`;
  return `${(nanos / NANOS_PER_MS).toFixed(1)} ms`;
}

export function formatAxisTime(nanos: number): string {
  const sec = nanos / NANOS_PER_SEC;
  if (sec >= 10) return `${sec.toFixed(1)}s`;
  if (sec >= 1) return `${sec.toFixed(2)}s`;
  return `${(nanos / NANOS_PER_MS).toFixed(0)}ms`;
}

export function formatPercent(ratio: number | null | undefined, digits = 1): string {
  if (ratio === null || ratio === undefined || Number.isNaN(ratio)) return '—';
  return `${(ratio * 100).toFixed(digits)}%`;
}

export function formatDelta(delta: number, suffix = ' ms'): string {
  const sign = delta > 0 ? '+' : '';
  return `${sign}${delta.toFixed(2)}${suffix}`;
}

export function formatCountDelta(delta: number): string {
  return delta > 0 ? `+${delta}` : String(delta);
}

export function categoryColor(cat: AttributionCategory): string {
  switch (cat) {
    case 'JDBC_EXECUTE':
      return 'var(--cat-jdbc-exec)';
    case 'JDBC_COMMIT_ROLLBACK':
      return 'var(--cat-jdbc-tx)';
    case 'JDBC_OTHER':
      return 'var(--cat-jdbc-other)';
    case 'EXTERNAL_IO_OBSERVED':
      return 'var(--cat-ext-io)';
    case 'NON_JDBC_RESIDUAL':
      return 'var(--cat-residual)';
    case 'UNKNOWN':
      return 'var(--cat-unknown)';
  }
}

export interface CanvasPalette {
  bgCanvas: string;
  bgGutter: string;
  gridColor: string;
  textMuted: string;
  textPrimary: string;
  accentPrimary: string;
  accentPrimaryDim: string;
  catJdbcExec: string;
  catJdbcTx: string;
  catJdbcOther: string;
  catExtIo: string;
  catResidual: string;
  catWait: string;
  catLock: string;
  catError: string;
  catUnknown: string;
  hatchBg: string;
  hatchStroke: string;
}

export function resolveCanvasPalette(): CanvasPalette {
  const styles =
    typeof window !== 'undefined' ? window.getComputedStyle(document.documentElement) : null;
  const read = (name: string, fallback: string) => styles?.getPropertyValue(name).trim() || fallback;
  const isLight =
    typeof document !== 'undefined' && document.documentElement.getAttribute('data-theme') === 'light';
  return {
    bgCanvas: read('--bg-canvas', isLight ? '#fafafa' : '#09090b'),
    bgGutter: read('--bg-surface', isLight ? '#ffffff' : '#111113'),
    gridColor: read('--border-subtle', isLight ? '#e4e4e7' : '#222226'),
    textMuted: read('--text-muted', '#71717a'),
    textPrimary: read('--text-primary', isLight ? '#09090b' : '#f4f4f5'),
    accentPrimary: read('--accent-primary', isLight ? '#18181b' : '#f4f4f5'),
    accentPrimaryDim: read('--accent-primary-dim', isLight ? 'rgba(24, 24, 27, 0.08)' : 'rgba(244, 244, 245, 0.1)'),
    catJdbcExec: read('--cat-jdbc-exec', isLight ? '#10b981' : '#34d399'),
    catJdbcTx: read('--cat-jdbc-tx', isLight ? '#7c3aed' : '#a78bfa'),
    catJdbcOther: read('--cat-jdbc-other', '#71717a'),
    catExtIo: read('--cat-ext-io', isLight ? '#2563eb' : '#60a5fa'),
    catResidual: read('--cat-residual', isLight ? '#ea580c' : '#fb923c'),
    catWait: read('--cat-wait', isLight ? '#ca8a04' : '#facc15'),
    catLock: read('--cat-lock', isLight ? '#dc2626' : '#f87171'),
    catError: read('--cat-error', isLight ? '#dc2626' : '#f87171'),
    catUnknown: read('--cat-unknown', isLight ? '#71717a' : '#52525b'),
    hatchBg: isLight ? 'rgba(113, 113, 122, 0.12)' : 'rgba(82, 82, 91, 0.22)',
    hatchStroke: isLight ? 'rgba(113, 113, 122, 0.35)' : 'rgba(161, 161, 170, 0.35)',
  };
}

export function categoryCanvasColor(cat: AttributionCategory, palette: CanvasPalette): string {
  switch (cat) {
    case 'JDBC_EXECUTE':
      return palette.catJdbcExec;
    case 'JDBC_COMMIT_ROLLBACK':
      return palette.catJdbcTx;
    case 'JDBC_OTHER':
      return palette.catJdbcOther;
    case 'EXTERNAL_IO_OBSERVED':
      return palette.catExtIo;
    case 'NON_JDBC_RESIDUAL':
      return palette.catResidual;
    case 'UNKNOWN':
      return palette.catUnknown;
  }
}

export function categoryLabel(cat: AttributionCategory): string {
  switch (cat) {
    case 'JDBC_EXECUTE':
      return 'JDBC Execute';
    case 'JDBC_COMMIT_ROLLBACK':
      return 'Commit / Rollback';
    case 'JDBC_OTHER':
      return 'JDBC Other';
    case 'EXTERNAL_IO_OBSERVED':
      return 'External I/O';
    case 'NON_JDBC_RESIDUAL':
      return 'Non-JDBC Residual';
    case 'UNKNOWN':
      return 'Unknown';
  }
}
