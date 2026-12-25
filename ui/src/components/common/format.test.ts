import { describe, expect, it } from 'vitest';
import {
  categoryColor,
  formatAxisTime,
  formatCountDelta,
  formatDelta,
  formatDurationNanos,
  formatPercent,
} from './format';

describe('format helpers', () => {
  it('formats durations and axis labels', () => {
    expect(formatDurationNanos(0)).toBe('0 ms');
    expect(formatDurationNanos(42_500_000)).toBe('42.5 ms');
    expect(formatDurationNanos(12_340_000_000)).toBe('12.34 s');
    expect(formatAxisTime(500_000_000)).toBe('500ms');
    expect(formatAxisTime(2_500_000_000)).toBe('2.50s');
    expect(formatAxisTime(15_000_000_000)).toBe('15.0s');
  });

  it('formats percentages and deltas cleanly', () => {
    expect(formatPercent(0.542)).toBe('54.2%');
    expect(formatDelta(-12.345)).toBe('-12.35 ms');
    expect(formatDelta(4.2)).toBe('+4.20 ms');
    expect(formatCountDelta(-5)).toBe('-5');
    expect(formatCountDelta(3)).toBe('+3');
    expect(formatCountDelta(0)).toBe('0');
  });

  it('maps attribution categories to theme CSS variables', () => {
    expect(categoryColor('JDBC_EXECUTE')).toBe('var(--cat-jdbc-exec)');
    expect(categoryColor('JDBC_COMMIT_ROLLBACK')).toBe('var(--cat-jdbc-tx)');
    expect(categoryColor('JDBC_OTHER')).toBe('var(--cat-jdbc-other)');
    expect(categoryColor('EXTERNAL_IO_OBSERVED')).toBe('var(--cat-ext-io)');
    expect(categoryColor('NON_JDBC_RESIDUAL')).toBe('var(--cat-residual)');
    expect(categoryColor('UNKNOWN')).toBe('var(--cat-unknown)');
  });
});
