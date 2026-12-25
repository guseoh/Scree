import { useQuery } from '@tanstack/react-query';
import { api } from './client';

export function useTargetStatus(pollMs = 2000) {
  return useQuery({
    queryKey: ['target-status'],
    queryFn: api.getTargetStatus,
    refetchInterval: pollMs,
    retry: 1,
  });
}

export function useCaptures(label?: string, tag?: string) {
  return useQuery({
    queryKey: ['captures', label ?? '', tag ?? ''],
    queryFn: () => api.listCaptures(label, tag),
    refetchInterval: 5000,
  });
}

export function useOverview(captureId?: string) {
  return useQuery({
    queryKey: ['overview', captureId],
    queryFn: () => api.getOverview(captureId!),
    enabled: Boolean(captureId),
  });
}

export function useTimeline(
  captureId: string | undefined,
  opts: { fromNanos?: number; toNanos?: number; route?: string; onlyContended?: boolean; limit?: number },
  enabled = true,
) {
  return useQuery({
    queryKey: ['timeline', captureId, opts],
    queryFn: () => api.getTimeline(captureId!, opts),
    enabled: Boolean(captureId) && enabled,
  });
}

export function useLeaseDetail(captureId: string | undefined, leaseId: number | null) {
  return useQuery({
    queryKey: ['lease-detail', captureId, leaseId],
    queryFn: () => api.getLeaseDetail(captureId!, leaseId!),
    enabled: Boolean(captureId) && leaseId !== null,
  });
}

export function useLocks(captureId?: string) {
  return useQuery({
    queryKey: ['locks', captureId],
    queryFn: () => api.getLocks(captureId!),
    enabled: Boolean(captureId),
  });
}

export function useSqlHotspots(captureId: string | undefined, sortBy: string, nPlusOneThreshold: number) {
  return useQuery({
    queryKey: ['sql-hotspots', captureId, sortBy, nPlusOneThreshold],
    queryFn: () => api.getSqlHotspots(captureId!, sortBy, nPlusOneThreshold),
    enabled: Boolean(captureId),
  });
}

export function useCompare(baseId?: string, targetId?: string) {
  return useQuery({
    queryKey: ['compare', baseId, targetId],
    queryFn: () => api.compare(baseId!, targetId!),
    enabled: Boolean(baseId) && Boolean(targetId),
  });
}
