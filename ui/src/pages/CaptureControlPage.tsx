import { useRef, useState, type DragEvent } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { ExternalLink, Play, Settings2, Sparkles, Square, Upload } from 'lucide-react';
import { Link, useNavigate } from 'react-router-dom';
import { api, type StartCapturePayload } from '../api/client';
import { useCaptures, useTargetStatus } from '../api/queries';
import { CaptureHistoryTable } from '../components/capture/CaptureHistoryTable';
import { CaptureLauncherCard } from '../components/capture/CaptureLauncherCard';
import { TargetConfigCard } from '../components/capture/TargetConfigCard';
import { ErrorBanner, LiveAlertFeed } from '../components/common/CommonBadges';
import { useToast } from '../components/common/ToastContext';
import { LiveKpiStrip } from '../components/layout/LiveKpiStrip';
import { TimelineCanvas } from '../components/timeline/TimelineCanvas';
import { useI18n } from '../i18n';
import type { CaptureSummary } from '../types/scree';
import type { LiveStreamResult } from '../ws/useLiveCaptureStream';

export function CaptureControlPage({
  activeCaptureId,
  onSelectCapture,
  onOpenLease,
  onSeedDemo,
  seedingDemo,
  liveStream,
}: {
  activeCaptureId?: string;
  onSelectCapture: (id: string | undefined) => void;
  onOpenLease: (leaseId: number, captureId?: string) => void;
  onSeedDemo: () => void;
  seedingDemo: boolean;
  liveStream: LiveStreamResult;
}) {
  const { locale, t } = useI18n();
  const { notify } = useToast();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const targetQuery = useTargetStatus(2000);
  const [labelFilter, setLabelFilter] = useState('');
  const [tagFilter, setTagFilter] = useState('');
  const [openPanel, setOpenPanel] = useState<'none' | 'connection' | 'launcher'>('none');
  const capturesQuery = useCaptures(labelFilter.trim() || undefined, tagFilter.trim() || undefined);

  const [compareIds, setCompareIds] = useState<string[]>([]);
  const [error, setError] = useState<unknown>(null);
  const [draggingFile, setDraggingFile] = useState(false);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  const target = targetQuery.data;
  const connected = Boolean(target?.connected);
  const isCapturing = target?.status?.state === 'CAPTURING';
  const liveCapId = target?.status?.currentCapture?.captureId;

  const updateTargetMutation = useMutation({
    mutationFn: (controlBaseUrl: string) => api.updateTargetConfig(controlBaseUrl),
    onSuccess: (res) => {
      setError(null);
      void queryClient.invalidateQueries({ queryKey: ['target-status'] });
      if (res.connected) {
        notify(t.toastTargetConnected(res.status?.appName ?? 'app'), 'ok');
      } else {
        notify(t.toastTargetOffline, 'warn');
      }
    },
    onError: setError,
  });

  const startMutation = useMutation({
    mutationFn: (payload: StartCapturePayload) => api.startCapture(payload),
    onSuccess: (res) => {
      setError(null);
      setOpenPanel('none');
      onSelectCapture(res.captureId);
      notify(t.toastCaptureStarted(res.captureId), 'ok');
      void queryClient.invalidateQueries({ queryKey: ['target-status'] });
      void queryClient.invalidateQueries({ queryKey: ['captures'] });
    },
    onError: setError,
  });

  const stopMutation = useMutation({
    mutationFn: api.stopCapture,
    onSuccess: () => {
      setError(null);
      notify(t.toastCaptureStopped, 'ok');
      void queryClient.invalidateQueries({ queryKey: ['target-status'] });
      void queryClient.invalidateQueries({ queryKey: ['captures'] });
      if (activeCaptureId) {
        void queryClient.invalidateQueries({ queryKey: ['overview', activeCaptureId] });
      }
    },
    onError: setError,
  });

  const patchMutation = useMutation({
    mutationFn: (item: { id: string; label: string; tags: string }) =>
      api.patchCapture(item.id, {
        label: item.label.trim(),
        tags: item.tags
          .split(',')
          .map((tag) => tag.trim())
          .filter(Boolean),
      }),
    onSuccess: () => {
      setError(null);
      notify(t.toastSavedMeta, 'ok');
      void queryClient.invalidateQueries({ queryKey: ['captures'] });
    },
    onError: setError,
  });

  const deleteMutation = useMutation({
    mutationFn: api.deleteCapture,
    onSuccess: (_, deletedId) => {
      setError(null);
      notify(t.toastDeleted, 'info');
      setCompareIds((prev) => prev.filter((id) => id !== deletedId));
      if (activeCaptureId === deletedId) {
        onSelectCapture(undefined);
      }
      void queryClient.invalidateQueries({ queryKey: ['captures'] });
    },
    onError: setError,
  });

  const reindexMutation = useMutation({
    mutationFn: api.reindexCapture,
    onSuccess: (res, id) => {
      setError(null);
      notify(t.toastReindexed(res.totalLeases), 'ok');
      void queryClient.invalidateQueries({ queryKey: ['captures'] });
      void queryClient.invalidateQueries({ queryKey: ['overview', id] });
      void queryClient.invalidateQueries({ queryKey: ['timeline', id] });
      void queryClient.invalidateQueries({ queryKey: ['locks', id] });
      void queryClient.invalidateQueries({ queryKey: ['sql-hotspots', id] });
      void queryClient.invalidateQueries({ queryKey: ['lease-detail', id] });
      void queryClient.invalidateQueries({ queryKey: ['compare'] });
    },
    onError: setError,
  });

  const importMutation = useMutation({
    mutationFn: (file: File) => api.importJsonl(file),
    onSuccess: (imported) => {
      setError(null);
      notify(
        locale === 'ko'
          ? `JSONL 캡처(${imported.label})를 불러왔습니다.`
          : `Imported JSONL capture (${imported.label}).`,
        'ok',
      );
      void queryClient.invalidateQueries({ queryKey: ['captures'] });
      onSelectCapture(imported.captureId);
      navigate(`/captures/${encodeURIComponent(imported.captureId)}/overview`);
    },
    onError: setError,
  });

  const handleFileSelected = (file: File | null | undefined) => {
    if (!file) return;
    importMutation.mutate(file);
  };

  const handleDragOver = (e: DragEvent<HTMLDivElement>) => {
    if (e.dataTransfer.types.includes('Files')) {
      e.preventDefault();
      if (!draggingFile) setDraggingFile(true);
    }
  };

  const handleDragLeave = (e: DragEvent<HTMLDivElement>) => {
    if (!e.currentTarget.contains(e.relatedTarget as Node | null)) {
      setDraggingFile(false);
    }
  };

  const handleDrop = (e: DragEvent<HTMLDivElement>) => {
    e.preventDefault();
    setDraggingFile(false);
    const file = e.dataTransfer.files?.[0];
    handleFileSelected(file);
  };

  const toggleCompare = (id: string) => {
    setCompareIds((prev) => {
      if (prev.includes(id)) return prev.filter((x) => x !== id);
      if (prev.length >= 2) return [prev[1], id];
      return [...prev, id];
    });
  };

  const copySnippet = async (snippet: string) => {
    try {
      await navigator.clipboard.writeText(snippet);
    } catch {
      // ignore
    }
    notify(t.toastCopied, 'ok');
  };

  const liveWindowEnd = Math.max(liveStream.maxOffsetNanos, 10_000_000_000);
  const liveWindowStart = Math.max(0, liveWindowEnd - 15_000_000_000);
  const captures: CaptureSummary[] = capturesQuery.data ?? [];

  return (
    <div
      onDragOver={handleDragOver}
      onDragLeave={handleDragLeave}
      onDrop={handleDrop}
      style={{
        display: 'flex',
        flexDirection: 'column',
        gap: 16,
        borderRadius: 10,
        outline: draggingFile ? '1.5px dashed var(--accent-primary)' : 'none',
        outlineOffset: 6,
        transition: 'outline-color 120ms ease',
      }}
    >
      <input
        ref={fileInputRef}
        type="file"
        accept=".jsonl,.ndjson,text/plain"
        style={{ display: 'none' }}
        onChange={(e) => {
          handleFileSelected(e.target.files?.[0]);
          e.target.value = '';
        }}
      />
      <div className="page-header">
        <h1 className="page-title">{locale === 'ko' ? '캡처' : 'Captures'}</h1>
        <div className="toolbar">
          {compareIds.length === 2 && (
            <button
              className="btn btn-primary btn-sm"
              onClick={() =>
                navigate(
                  `/compare?base=${encodeURIComponent(compareIds[0])}&target=${encodeURIComponent(compareIds[1])}`,
                )
              }
            >
              {t.compareSelectedBtn(2)}
            </button>
          )}
          <button
            className="btn btn-sm"
            onClick={() => fileInputRef.current?.click()}
            disabled={importMutation.isPending}
            title={locale === 'ko' ? 'events.jsonl 파일 선택 또는 화면에 드롭' : 'Import events.jsonl or drop file here'}
          >
            <Upload size={12} />
            {importMutation.isPending
              ? locale === 'ko'
                ? '가져오는 중...'
                : 'Importing...'
              : locale === 'ko'
                ? 'JSONL 가져오기'
                : 'Import JSONL'}
          </button>
          {captures.length > 0 && (
            <button className="btn btn-sm" onClick={onSeedDemo} disabled={seedingDemo}>
              <Sparkles size={12} />
              {locale === 'ko' ? '샘플 불러오기' : 'Load Demo'}
            </button>
          )}
        </div>
      </div>

      <ErrorBanner error={error} />

      <div className="control-bar">
        <div className="toolbar" style={{ gap: 10 }}>
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontWeight: 600 }}>
            <span
              className="dot"
              style={{ background: connected ? 'var(--status-live)' : 'var(--text-muted)' }}
            />
            {connected
              ? t.connectedWith(target?.status?.appName ?? 'spring-boot-app')
              : t.targetDisconnected}
          </span>
          <span className="mono" style={{ fontSize: 11.5, color: 'var(--text-muted)' }}>
            {target?.controlBaseUrl ?? 'http://127.0.0.1:8080/internal/scree'}
          </span>
        </div>

        <div className="toolbar">
          <button
            className="btn btn-sm"
            onClick={() => setOpenPanel((p) => (p === 'connection' ? 'none' : 'connection'))}
          >
            <Settings2 size={12} />
            {locale === 'ko' ? '연결 설정' : 'Connection'}
          </button>

          {isCapturing ? (
            <button
              className="btn btn-danger btn-sm"
              onClick={() => stopMutation.mutate()}
              disabled={stopMutation.isPending}
            >
              <Square size={11} /> {t.stopAndAnalyzeBtn}
            </button>
          ) : (
            <button
              className={`btn btn-sm ${connected ? 'btn-primary' : ''}`}
              onClick={() => setOpenPanel((p) => (p === 'launcher' ? 'none' : 'launcher'))}
            >
              <Play size={11} /> {locale === 'ko' ? '새 캡처' : 'New Capture'}
            </button>
          )}
        </div>
      </div>

      {openPanel === 'connection' && (
        <TargetConfigCard
          target={target}
          saving={updateTargetMutation.isPending}
          onSave={(url) => updateTargetMutation.mutate(url)}
          onCopySnippet={(s) => void copySnippet(s)}
        />
      )}

      {openPanel === 'launcher' && (
        <CaptureLauncherCard
          connected={connected}
          isCapturing={isCapturing}
          starting={startMutation.isPending}
          stopping={stopMutation.isPending}
          onStart={(payload) => startMutation.mutate(payload)}
          onStop={() => stopMutation.mutate()}
        />
      )}

      {isCapturing && liveCapId && (
        <>
          <LiveKpiStrip kpis={liveStream.kpis} connectionState={liveStream.connectionState} />
          <div className="card">
            <div className="card-title">
              <span>{t.liveMiniTimeline(liveCapId)}</span>
              <Link to={`/captures/${encodeURIComponent(liveCapId)}/timeline`} className="btn btn-sm">
                <ExternalLink size={12} /> {t.openFullTimeline}
              </Link>
            </div>
            <TimelineCanvas
              lanes={liveStream.lanes}
              failedAcquires={liveStream.failedAcquires}
              pollGaps={liveStream.pollGaps}
              fromNanos={liveWindowStart}
              toNanos={liveWindowEnd}
              height={220}
              onSelectLease={(leaseId) => onOpenLease(leaseId, liveCapId)}
            />
          </div>
          <LiveAlertFeed alerts={liveStream.alerts} onClear={liveStream.clearAlerts} />
        </>
      )}

      <CaptureHistoryTable
        captures={captures}
        labelFilter={labelFilter}
        tagFilter={tagFilter}
        onLabelFilterChange={setLabelFilter}
        onTagFilterChange={setTagFilter}
        compareIds={compareIds}
        onToggleCompare={toggleCompare}
        onOpenCapture={(captureId) => {
          onSelectCapture(captureId);
          navigate(`/captures/${encodeURIComponent(captureId)}/overview`);
        }}
        onSaveEdit={(item, onDone) => patchMutation.mutate(item, { onSuccess: onDone })}
        onReindex={(captureId) => reindexMutation.mutate(captureId)}
        onDelete={(captureId) => deleteMutation.mutate(captureId)}
        onSeedDemo={onSeedDemo}
        onOpenConnectionSetup={() => setOpenPanel('connection')}
        seedingDemo={seedingDemo}
        savingId={patchMutation.isPending ? patchMutation.variables?.id : undefined}
        reindexingId={reindexMutation.isPending ? reindexMutation.variables : undefined}
        deletingId={deleteMutation.isPending ? deleteMutation.variables : undefined}
      />
    </div>
  );
}
