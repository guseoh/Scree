export interface RangeResult {
  from: number;
  to: number;
  reset?: boolean;
}

const MIN_SPAN_NANOS = 1_000_000;

export function isEditableEventTarget(target: EventTarget | null): boolean {
  if (!target || typeof target !== 'object') return false;
  const el = target as { tagName?: string; isContentEditable?: boolean };
  if (el.isContentEditable) return true;
  const tag = (el.tagName ?? '').toUpperCase();
  return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT';
}

export function computeKeyboardRangeAction(
  key: string,
  fromNanos: number,
  toNanos: number,
  fullDurationNanos: number,
): RangeResult | null {
  const span = Math.max(MIN_SPAN_NANOS, toNanos - fromNanos);
  const maxEnd = Math.max(fullDurationNanos, toNanos, MIN_SPAN_NANOS);
  const lower = key.length === 1 ? key.toLowerCase() : key;

  switch (lower) {
    case 'w':
    case '+':
    case '=': {
      const center = fromNanos + span / 2;
      const nextSpan = Math.max(MIN_SPAN_NANOS, span * 0.65);
      const nextFrom = Math.max(0, center - nextSpan / 2);
      return { from: nextFrom, to: nextFrom + nextSpan };
    }
    case 's':
    case '-': {
      const center = fromNanos + span / 2;
      const nextSpan = Math.min(maxEnd, Math.max(MIN_SPAN_NANOS, span * 1.5));
      let nextFrom = Math.max(0, center - nextSpan / 2);
      if (nextFrom + nextSpan > maxEnd) {
        nextFrom = Math.max(0, maxEnd - nextSpan);
      }
      return { from: nextFrom, to: Math.min(maxEnd, nextFrom + nextSpan) };
    }
    case 'a':
    case 'ArrowLeft': {
      const step = Math.max(MIN_SPAN_NANOS, span * 0.2);
      const nextFrom = Math.max(0, fromNanos - step);
      return { from: nextFrom, to: nextFrom + span };
    }
    case 'd':
    case 'ArrowRight': {
      const step = Math.max(MIN_SPAN_NANOS, span * 0.2);
      const nextFrom = Math.min(Math.max(0, maxEnd - span), fromNanos + step);
      return { from: nextFrom, to: nextFrom + span };
    }
    case '0':
      return { from: 0, to: maxEnd, reset: true };
    default:
      return null;
  }
}

export function matchesLeaseQuery(
  lease: { leaseId: number; route: string | null; poolName?: string | null },
  query: string,
): boolean {
  const q = query.trim().toLowerCase();
  if (!q) return true;
  const normalizedId = q.startsWith('#') ? q.slice(1) : q;
  if (String(lease.leaseId).includes(normalizedId)) return true;
  if (`lease #${lease.leaseId}`.includes(q)) return true;
  if (lease.route && lease.route.toLowerCase().includes(q)) return true;
  if (lease.poolName && lease.poolName.toLowerCase().includes(q)) return true;
  return false;
}
