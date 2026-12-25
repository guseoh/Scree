import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import type {
  CaptureCompletedMessage,
  LiveAlertMessage,
  LiveKpis,
  LiveWsMessage,
} from '../types/scree';
import {
  applySnapshot,
  applyTick,
  checkSeqGap,
  createRingBufferState,
  groupLeasesIntoLanes,
  type RingBufferState,
} from './liveRingBuffer';

export type WsConnectionState = 'idle' | 'connecting' | 'connected' | 'reconnecting' | 'closed';

export interface LiveStreamResult {
  captureId: string | undefined;
  connectionState: WsConnectionState;
  status: string;
  completeness: string;
  kpis: LiveKpis | null;
  lanes: ReturnType<typeof groupLeasesIntoLanes>;
  failedAcquires: RingBufferState['failedAcquires'];
  pollGaps: RingBufferState['pollGaps'];
  maxOffsetNanos: number;
  alerts: LiveAlertMessage[];
  clearAlerts: () => void;
  summary: CaptureCompletedMessage['summary'] | null;
}

const BACKOFF_MS = [500, 1000, 2000, 5000];

export function useLiveCaptureStream(captureId: string | undefined, enabled: boolean): LiveStreamResult {
  const queryClient = useQueryClient();
  const [streamCaptureId, setStreamCaptureId] = useState<string | undefined>(undefined);
  const [connectionState, setConnectionState] = useState<WsConnectionState>('idle');
  const [status, setStatus] = useState<string>('CAPTURING');
  const [completeness, setCompleteness] = useState<string>('INCOMPLETE');
  const [kpis, setKpis] = useState<LiveKpis | null>(null);
  const [ring, setRing] = useState<RingBufferState>(() => createRingBufferState());
  const [alerts, setAlerts] = useState<LiveAlertMessage[]>([]);
  const [summary, setSummary] = useState<CaptureCompletedMessage['summary'] | null>(null);

  const ringRef = useRef<RingBufferState>(ring);
  ringRef.current = ring;

  const clearAlerts = useCallback(() => setAlerts([]), []);

  useEffect(() => {
    const empty = createRingBufferState();
    ringRef.current = empty;
    setRing(empty);
    setKpis(null);
    setAlerts([]);
    setSummary(null);
    setStatus('CAPTURING');
    setCompleteness('INCOMPLETE');

    if (!captureId || !enabled) {
      setStreamCaptureId(undefined);
      setConnectionState('idle');
      return;
    }

    setStreamCaptureId(captureId);

    let cancelled = false;
    let attempt = 0;
    let ws: WebSocket | null = null;
    let reconnectTimer: number | null = null;
    let finished = false;

    const connect = () => {
      if (cancelled || finished) return;
      setConnectionState(attempt === 0 ? 'connecting' : 'reconnecting');
      const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
      const url = `${protocol}//${window.location.host}/ws/captures/${encodeURIComponent(captureId)}/live`;
      ws = new WebSocket(url);

      ws.onopen = () => {
        if (cancelled) return;
        attempt = 0;
        setConnectionState('connected');
      };

      ws.onmessage = (event) => {
        if (cancelled) return;
        let msg: LiveWsMessage;
        try {
          msg = JSON.parse(String(event.data)) as LiveWsMessage;
        } catch {
          return;
        }
        if (msg.type === 'SNAPSHOT') {
          const next = applySnapshot(msg.seq, msg.recentLeases, msg.recentFailedAcquires, msg.pollGaps);
          ringRef.current = next;
          setRing(next);
          setStatus(msg.status);
          setCompleteness(msg.completeness);
          setKpis(msg.kpis);
          return;
        }
        if (msg.type === 'LIVE_TICK') {
          const { state: next, needsResync } = applyTick(
            ringRef.current,
            msg.seq,
            msg.windowNanos.to,
            msg.newLeases,
            msg.newFailedAcquires,
            msg.pollGaps,
          );
          ringRef.current = next;
          setRing(next);
          setKpis(msg.kpis);
          if (needsResync && ws?.readyState === WebSocket.OPEN) {
            ws.send(JSON.stringify({ type: 'RESYNC' }));
          }
          return;
        }
        if (msg.type === 'ALERT') {
          if (ringRef.current.lastSeq !== null && msg.seq <= ringRef.current.lastSeq) {
            return;
          }
          const needsResync = checkSeqGap(ringRef.current.lastSeq, msg.seq);
          ringRef.current = { ...ringRef.current, lastSeq: Math.max(ringRef.current.lastSeq ?? 0, msg.seq) };
          setRing(ringRef.current);
          setAlerts((prev) => [msg, ...prev].slice(0, 20));
          if (needsResync && ws?.readyState === WebSocket.OPEN) {
            ws.send(JSON.stringify({ type: 'RESYNC' }));
          }
          return;
        }
        if (msg.type === 'CAPTURE_COMPLETED' || msg.type === 'CAPTURE_FAILED') {
          finished = true;
          setStatus(msg.type === 'CAPTURE_COMPLETED' ? 'COMPLETED' : 'FAILED');
          setCompleteness(msg.completeness);
          setSummary(msg.summary);
          setConnectionState('closed');
          void queryClient.invalidateQueries({ queryKey: ['captures'] });
          void queryClient.invalidateQueries({ queryKey: ['overview', captureId] });
          void queryClient.invalidateQueries({ queryKey: ['timeline', captureId] });
          void queryClient.invalidateQueries({ queryKey: ['locks', captureId] });
          void queryClient.invalidateQueries({ queryKey: ['sql-hotspots', captureId] });
          void queryClient.invalidateQueries({ queryKey: ['lease-detail', captureId] });
          void queryClient.invalidateQueries({ queryKey: ['target-status'] });
        }
      };

      ws.onclose = () => {
        if (cancelled || finished) return;
        const delay = BACKOFF_MS[Math.min(attempt, BACKOFF_MS.length - 1)];
        attempt += 1;
        setConnectionState('reconnecting');
        reconnectTimer = window.setTimeout(connect, delay);
      };

      ws.onerror = () => {
        // onclose will handle reconnect backoff
      };
    };

    connect();

    return () => {
      cancelled = true;
      if (reconnectTimer !== null) window.clearTimeout(reconnectTimer);
      if (ws) {
        ws.onopen = null;
        ws.onmessage = null;
        ws.onclose = null;
        ws.onerror = null;
        if (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING) {
          ws.close();
        }
      }
    };
  }, [captureId, enabled, queryClient]);

  const lanes = useMemo(() => groupLeasesIntoLanes(ring.leases), [ring.leases]);

  return {
    captureId: streamCaptureId,
    connectionState,
    status,
    completeness,
    kpis,
    lanes,
    failedAcquires: ring.failedAcquires,
    pollGaps: ring.pollGaps,
    maxOffsetNanos: ring.maxOffsetNanos,
    alerts,
    clearAlerts,
    summary,
  };
}
