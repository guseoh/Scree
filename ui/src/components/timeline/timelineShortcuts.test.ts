import { describe, expect, it } from 'vitest';
import { computeKeyboardRangeAction, isEditableEventTarget, matchesLeaseQuery } from './timelineShortcuts';

describe('timelineShortcuts', () => {
  const MS = 1_000_000;

  it('zooms in (W/+), zooms out (S/-), pans (A/D), and resets (0)', () => {
    const zoomIn = computeKeyboardRangeAction('w', 100 * MS, 200 * MS, 1000 * MS);
    expect(zoomIn).not.toBeNull();
    expect(zoomIn!.to - zoomIn!.from).toBeCloseTo(65 * MS, -2);

    const zoomOut = computeKeyboardRangeAction('S', 100 * MS, 200 * MS, 1000 * MS);
    expect(zoomOut).not.toBeNull();
    expect(zoomOut!.to - zoomOut!.from).toBeCloseTo(150 * MS, -2);

    const panLeft = computeKeyboardRangeAction('a', 100 * MS, 200 * MS, 1000 * MS);
    expect(panLeft).toEqual({ from: 80 * MS, to: 180 * MS });

    const panRight = computeKeyboardRangeAction('ArrowRight', 100 * MS, 200 * MS, 1000 * MS);
    expect(panRight).toEqual({ from: 120 * MS, to: 220 * MS });

    const reset = computeKeyboardRangeAction('0', 100 * MS, 200 * MS, 1000 * MS);
    expect(reset).toEqual({ from: 0, to: 1000 * MS, reset: true });

    expect(computeKeyboardRangeAction('q', 0, 100 * MS, 1000 * MS)).toBeNull();
  });

  it('ignores editable elements and matches lease search queries', () => {
    expect(isEditableEventTarget({ tagName: 'INPUT' } as unknown as EventTarget)).toBe(true);
    expect(isEditableEventTarget({ tagName: 'SELECT' } as unknown as EventTarget)).toBe(true);
    expect(isEditableEventTarget({ tagName: 'DIV' } as unknown as EventTarget)).toBe(false);

    const lease = { leaseId: 42, route: 'POST /api/orders/checkout', poolName: 'pool-primary' };
    expect(matchesLeaseQuery(lease, '')).toBe(true);
    expect(matchesLeaseQuery(lease, '#42')).toBe(true);
    expect(matchesLeaseQuery(lease, 'checkout')).toBe(true);
    expect(matchesLeaseQuery(lease, 'primary')).toBe(true);
    expect(matchesLeaseQuery(lease, 'inventory')).toBe(false);
  });
});
