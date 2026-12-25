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
      return '#2DD4BF';
    case 'JDBC_COMMIT_ROLLBACK':
      return '#A78BFA';
    case 'JDBC_OTHER':
      return '#64748B';
    case 'NON_JDBC_RESIDUAL':
      return '#FB923C';
    case 'UNKNOWN':
      return '#475569';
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
    case 'NON_JDBC_RESIDUAL':
      return 'Non-JDBC Residual';
    case 'UNKNOWN':
      return 'Unknown';
  }
}
