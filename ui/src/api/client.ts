import type {
  CaptureOverview,
  CaptureSummary,
  CompareReport,
  LeaseDetailResponse,
  LocksResponse,
  SqlHotspotsResponse,
  TargetStatusResponse,
  TimelineResponse,
} from '../types/scree';

export class ApiError extends Error {
  readonly status: number;
  readonly errorCode: string;

  constructor(status: number, errorCode: string, message: string) {
    super(message);
    this.status = status;
    this.errorCode = errorCode;
  }
}

async function requestJson<T>(url: string, init?: RequestInit): Promise<T> {
  const resp = await fetch(url, {
    ...init,
    headers: {
      'Content-Type': 'application/json',
      ...(init?.headers ?? {}),
    },
  });
  const text = await resp.text();
  if (!resp.ok) {
    let errorCode = 'HTTP_' + resp.status;
    let message = text || resp.statusText;
    try {
      const parsed = JSON.parse(text) as { errorCode?: string; message?: string };
      if (parsed.errorCode) errorCode = parsed.errorCode;
      if (parsed.message) message = parsed.message;
    } catch {
      // keep raw message
    }
    throw new ApiError(resp.status, errorCode, message);
  }
  if (!text) return {} as T;
  try {
    return JSON.parse(text) as T;
  } catch (err) {
    throw new ApiError(
      resp.status,
      'INVALID_JSON',
      `Failed to parse JSON response from ${url}: ${err instanceof Error ? err.message : String(err)}`,
    );
  }
}

export interface StartCapturePayload {
  label: string;
  tags: string[];
  durationSeconds?: number | null;
  sqlFingerprintMode: 'NORMALIZED' | 'HASH_ONLY' | 'OFF';
  lockPolling: { enabled: boolean; intervalMs: number };
}

export const api = {
  getTargetStatus: (signal?: AbortSignal) =>
    requestJson<TargetStatusResponse>('/api/target/status', { signal }),
  updateTargetConfig: (controlBaseUrl: string) =>
    requestJson<TargetStatusResponse>('/api/target/config', {
      method: 'PUT',
      body: JSON.stringify({ controlBaseUrl }),
    }),
  startCapture: (payload: StartCapturePayload) =>
    requestJson<{ captureId: string; state: string; eventsPath: string }>('/api/captures/start', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  stopCapture: () =>
    requestJson<{
      captureId: string;
      state: string;
      completeness: string;
      ingested?: boolean;
    }>('/api/captures/stop', { method: 'POST' }),

  listCaptures: async (label?: string, tag?: string, signal?: AbortSignal) => {
    const params = new URLSearchParams();
    if (label) params.set('label', label);
    if (tag) params.set('tag', tag);
    const qs = params.toString();
    const res = await requestJson<{ captures: CaptureSummary[] }>(`/api/captures${qs ? `?${qs}` : ''}`, {
      signal,
    });
    return res.captures;
  },
  seedDemo: async () => {
    const res = await requestJson<{ captures: CaptureSummary[] }>('/api/demo/seed', { method: 'POST' });
    return res.captures;
  },
  importJsonl: async (file: File, label?: string) => {
    const text = await file.text();
    const qs = label ? `?label=${encodeURIComponent(label)}` : '';
    return requestJson<CaptureSummary>(`/api/captures/import${qs}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-ndjson' },
      body: text,
    });
  },
  patchCapture: (captureId: string, body: { label?: string; tags?: string[] }) =>
    requestJson<CaptureSummary>(`/api/captures/${encodeURIComponent(captureId)}`, {
      method: 'PATCH',
      body: JSON.stringify(body),
    }),
  deleteCapture: (captureId: string) =>
    requestJson<{ deleted: boolean; captureId: string }>(`/api/captures/${encodeURIComponent(captureId)}`, {
      method: 'DELETE',
    }),
  reindexCapture: (captureId: string) =>
    requestJson<{ captureId: string; status: string; completeness: string; totalLeases: number }>(
      `/api/captures/${encodeURIComponent(captureId)}/reindex`,
      { method: 'POST' },
    ),

  poolWaits: (captureId: string, signal?: AbortSignal) =>
    requestJson<import('../types/scree').PoolWaits>(`/api/captures/${encodeURIComponent(captureId)}/pool-waits`, { signal }),

  getOverview: (captureId: string, signal?: AbortSignal) =>
    requestJson<CaptureOverview>(`/api/captures/${encodeURIComponent(captureId)}/overview`, { signal }),

  getTimeline: (
    captureId: string,
    opts?: { fromNanos?: number; toNanos?: number; route?: string; pool?: string; onlyContended?: boolean; limit?: number },
    signal?: AbortSignal,
  ) => {
    const params = new URLSearchParams();
    if (opts?.fromNanos !== undefined) params.set('fromNanos', String(Math.floor(opts.fromNanos)));
    if (opts?.toNanos !== undefined) params.set('toNanos', String(Math.ceil(opts.toNanos)));
    if (opts?.route) params.set('route', opts.route);
    if (opts?.pool) params.set('pool', opts.pool);
    if (opts?.onlyContended) params.set('onlyContended', 'true');
    if (opts?.limit !== undefined) params.set('limit', String(opts.limit));
    const qs = params.toString();
    return requestJson<TimelineResponse>(
      `/api/captures/${encodeURIComponent(captureId)}/timeline${qs ? `?${qs}` : ''}`,
      { signal },
    );
  },

  requestFlow: (captureId: string, requestId: number, signal?: AbortSignal) =>
    requestJson<Array<{kind: string; leaseId: number | null; transactionId: number | null; outcome: string;
      startNanos: number; endNanos: number; site: string | null; fingerprint: string | null}>>(
      `/api/captures/${encodeURIComponent(captureId)}/requests/${requestId}`, { signal }),

  getLeaseDetail: (captureId: string, leaseId: number, signal?: AbortSignal) =>
    requestJson<LeaseDetailResponse>(
      `/api/captures/${encodeURIComponent(captureId)}/leases/${leaseId}`,
      { signal },
    ),

  getLocks: (captureId: string, signal?: AbortSignal) =>
    requestJson<LocksResponse>(`/api/captures/${encodeURIComponent(captureId)}/locks`, { signal }),

  getSqlHotspots: (captureId: string, sortBy = 'totalTime', nPlusOneThreshold = 5, signal?: AbortSignal) =>
    requestJson<SqlHotspotsResponse>(
      `/api/captures/${encodeURIComponent(captureId)}/sql-hotspots?sortBy=${encodeURIComponent(sortBy)}&nPlusOneThreshold=${nPlusOneThreshold}`,
      { signal },
    ),

  compare: (baseId: string, targetId: string, signal?: AbortSignal) =>
    requestJson<CompareReport>(
      `/api/compare?base=${encodeURIComponent(baseId)}&target=${encodeURIComponent(targetId)}`,
      { signal },
    ),

  perfettoUrl: (captureId: string) => `/api/captures/${encodeURIComponent(captureId)}/export/perfetto`,
  markdownReportUrl: (captureId: string) => `/api/captures/${encodeURIComponent(captureId)}/export/markdown`,
  markdownCompareUrl: (baseId: string, targetId: string) =>
    `/api/compare/export/markdown?base=${encodeURIComponent(baseId)}&target=${encodeURIComponent(targetId)}`,
};
