import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { api } from './client';

export function useTargetStatus(pollMs = 2000) {
  return useQuery({
    queryKey: ['target-status'],
    queryFn: ({ signal }) => api.getTargetStatus(signal),
    refetchInterval: pollMs,
    retry: 1,
  });
}

export function useCaptures(label?: string, tag?: string) {
  return useQuery({
    queryKey: ['captures', label ?? '', tag ?? ''],
    queryFn: ({ signal }) => api.listCaptures(label, tag, signal),
    refetchInterval: 5000,
  });
}

export function useOverview(captureId?: string) {
  return useQuery({
    queryKey: ['overview', captureId],
    queryFn: ({ signal }) => api.getOverview(captureId!, signal),
    enabled: Boolean(captureId),
  });
}

export function useTimeline(
  captureId: string | undefined,
  opts: { fromNanos?: number; toNanos?: number; route?: string; pool?: string; onlyContended?: boolean; limit?: number },
  enabled = true,
) {
  return useQuery({
    queryKey: ['timeline', captureId, opts],
    queryFn: ({ signal }) => api.getTimeline(captureId!, opts, signal),
    enabled: Boolean(captureId) && enabled,
    placeholderData: keepPreviousData,
  });
}

export function useLeaseDetail(captureId: string | undefined, leaseId: number | null) {
  return useQuery({
    queryKey: ['lease-detail', captureId, leaseId],
    queryFn: ({ signal }) => api.getLeaseDetail(captureId!, leaseId!, signal),
    enabled: Boolean(captureId) && leaseId !== null,
  });
}

export function useLocks(captureId?: string) {
  return useQuery({
    queryKey: ['locks', captureId],
    queryFn: ({ signal }) => api.getLocks(captureId!, signal),
    enabled: Boolean(captureId),
  });
}

export function useSqlHotspots(captureId: string | undefined, sortBy: string, nPlusOneThreshold: number) {
  return useQuery({
    queryKey: ['sql-hotspots', captureId, sortBy, nPlusOneThreshold],
    queryFn: ({ signal }) => api.getSqlHotspots(captureId!, sortBy, nPlusOneThreshold, signal),
    enabled: Boolean(captureId),
    placeholderData: keepPreviousData,
  });
}

export function useCompare(baseId?: string, targetId?: string) {
  return useQuery({
    queryKey: ['compare', baseId, targetId],
    queryFn: ({ signal }) => api.compare(baseId!, targetId!, signal),
    enabled: Boolean(baseId) && Boolean(targetId),
  });
}
