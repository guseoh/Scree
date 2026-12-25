import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { ChevronDown, ChevronUp, Copy, ExternalLink, Sparkles } from 'lucide-react';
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

const SPRING_SETUP_SNIPPET = `# application-scree.properties (로컬/격리 부하 테스트용)
scree.control.enabled=true
scree.captures.dir=\${user.home}/.scree/captures
scree.lock-polling.enabled=true`;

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
  const { t } = useI18n();
  const { notify } = useToast();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const targetQuery = useTargetStatus(2000);
  const [labelFilter, setLabelFilter] = useState('');
  const [tagFilter, setTagFilter] = useState('');
  const [showSnippet, setShowSnippet] = useState(false);
  const capturesQuery = useCaptures(labelFilter.trim() || undefined, tagFilter.trim() || undefined);

  const [compareIds, setCompareIds] = useState<string[]>([]);
  const [error, setError] = useState<unknown>(null);

  const target = targetQuery.data;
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

  const toggleCompare = (id: string) => {
    setCompareIds((prev) => {
      if (prev.includes(id)) return prev.filter((x) => x !== id);
      if (prev.length >= 2) return [prev[1], id];
      return [...prev, id];
    });
  };

  const copySetupSnippet = async () => {
    try {
      await navigator.clipboard.writeText(SPRING_SETUP_SNIPPET);
      notify(t.toastCopied, 'ok');
    } catch {
      notify(t.toastCopied, 'info');
    }
  };

  const liveWindowEnd = Math.max(liveStream.maxOffsetNanos, 10_000_000_000);
  const liveWindowStart = Math.max(0, liveWindowEnd - 15_000_000_000);
  const captures: CaptureSummary[] = capturesQuery.data ?? [];
  const showOnboarding = captures.length === 0 && !isCapturing;

  return (
    <>
      <div className="page-header">
        <div>
          <h1 className="page-title">{t.capturePageTitle}</h1>
          <p className="page-subtitle">{t.capturePageSubtitle}</p>
        </div>
        <div className="toolbar">
          {!showOnboarding && (
            <button className="btn btn-sm" onClick={onSeedDemo} disabled={seedingDemo}>
              <Sparkles size={13} />
              {seedingDemo ? t.loadingDemo : t.loadDemoBtn}
            </button>
          )}
          {compareIds.length === 2 && (
            <button
              className="btn btn-primary"
              onClick={() =>
                navigate(
                  `/compare?base=${encodeURIComponent(compareIds[0])}&target=${encodeURIComponent(compareIds[1])}`,
                )
              }
            >
              {t.compareSelectedBtn(2)}
            </button>
          )}
        </div>
      </div>

      <ErrorBanner error={error} />

      {showOnboarding && (
        <section className="card-hero" aria-label={t.onboardingBadge}>
          <div className="hero-header">
            <div>
              <span className="badge badge-ok">{t.onboardingBadge}</span>
              <h2 className="hero-title">{t.onboardingTitle}</h2>
              <p className="hero-desc">{t.onboardingDesc}</p>
            </div>
            <div className="toolbar">
              <button className="btn btn-primary" onClick={onSeedDemo} disabled={seedingDemo}>
                <Sparkles size={14} />
                {seedingDemo ? t.loadingDemo : t.loadDemoBtn}
              </button>
              <button className="btn" onClick={() => setShowSnippet((v) => !v)}>
                {showSnippet ? <ChevronUp size={14} /> : <ChevronDown size={14} />}
                {showSnippet ? t.hideSetupSnippet : t.showSetupSnippet}
              </button>
            </div>
          </div>

          <div className="step-grid">
            <div className="step-box">
              <div className="step-box-title">{t.step1Title}</div>
              <div className="step-box-desc">{t.step1Desc}</div>
            </div>
            <div className="step-box">
              <div className="step-box-title">{t.step2Title}</div>
              <div className="step-box-desc">{t.step2Desc}</div>
            </div>
            <div className="step-box">
              <div className="step-box-title">{t.step3Title}</div>
              <div className="step-box-desc">{t.step3Desc}</div>
            </div>
          </div>

          {showSnippet && (
            <div className="code-snippet-wrap">
              <div className="code-snippet-head">
                <span className="mono">application-scree.properties</span>
                <button className="btn btn-sm" onClick={() => void copySetupSnippet()}>
                  <Copy size={12} /> {t.copySnippet}
                </button>
              </div>
              <pre className="code-snippet">{SPRING_SETUP_SNIPPET}</pre>
            </div>
          )}
        </section>
      )}

      <TargetConfigCard
        target={target}
        saving={updateTargetMutation.isPending}
        onSave={(url) => updateTargetMutation.mutate(url)}
      />

      <CaptureLauncherCard
        connected={Boolean(target?.connected)}
        isCapturing={isCapturing}
        starting={startMutation.isPending}
        stopping={stopMutation.isPending}
        onStart={(payload) => startMutation.mutate(payload)}
        onStop={() => stopMutation.mutate()}
      />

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
        seedingDemo={seedingDemo}
        savingId={patchMutation.isPending ? patchMutation.variables?.id : undefined}
        reindexingId={reindexMutation.isPending ? reindexMutation.variables : undefined}
        deletingId={deleteMutation.isPending ? deleteMutation.variables : undefined}
      />
    </>
  );
}
