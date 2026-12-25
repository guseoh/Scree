import { useEffect, useState } from 'react';
import { QueryClient, QueryClientProvider, useMutation, useQueryClient } from '@tanstack/react-query';
import { BrowserRouter, Navigate, Route, Routes, useMatch, useNavigate } from 'react-router-dom';
import { api } from './api/client';
import { useCaptures, useTargetStatus } from './api/queries';
import { GlobalTopBar } from './components/layout/GlobalTopBar';
import { InspectorDrawer } from './components/layout/InspectorDrawer';
import { SidebarNav } from './components/layout/SidebarNav';
import { ErrorBanner } from './components/common/CommonBadges';
import { CaptureControlPage } from './pages/CaptureControlPage';
import { ComparePage } from './pages/ComparePage';
import { LocksPage } from './pages/LocksPage';
import { OverviewPage } from './pages/OverviewPage';
import { SqlPage } from './pages/SqlPage';
import { TimelinePage } from './pages/TimelinePage';
import { useLiveCaptureStream } from './ws/useLiveCaptureStream';

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 2_000,
      refetchOnWindowFocus: false,
    },
  },
});

function AppShell() {
  const navigate = useNavigate();
  const qc = useQueryClient();
  const matchCap = useMatch('/captures/:id/:section');
  const capturesQuery = useCaptures();
  const targetQuery = useTargetStatus(2000);

  const [selectedCaptureId, setSelectedCaptureId] = useState<string | undefined>(undefined);
  const [trackedLiveCaptureId, setTrackedLiveCaptureId] = useState<string | undefined>(undefined);
  const [inspectorTarget, setInspectorTarget] = useState<{ captureId: string; leaseId: number } | null>(null);
  const [theme, setTheme] = useState<'dark' | 'light'>(() =>
    document.documentElement.getAttribute('data-theme') === 'light' ? 'light' : 'dark',
  );

  const routeCaptureId = matchCap?.params.id;
  const routeSection = matchCap?.params.section;
  const activeCaptureId = routeCaptureId ?? selectedCaptureId ?? capturesQuery.data?.[0]?.captureId;
  const inspectorLeaseId =
    inspectorTarget && inspectorTarget.captureId === activeCaptureId ? inspectorTarget.leaseId : null;

  useEffect(() => {
    if (routeCaptureId && routeCaptureId !== selectedCaptureId) {
      setSelectedCaptureId(routeCaptureId);
    }
  }, [routeCaptureId, selectedCaptureId]);

  useEffect(() => {
    setInspectorTarget((prev) => (prev && prev.captureId !== activeCaptureId ? null : prev));
  }, [activeCaptureId]);

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', theme);
  }, [theme]);

  const targetStatus = targetQuery.data;
  const targetState = targetStatus?.status?.state;
  const isCapturing = targetState === 'CAPTURING';
  const isDraining = targetState === 'DRAINING';
  const serverLiveCaptureId =
    isCapturing || isDraining ? targetStatus?.status?.currentCapture?.captureId : undefined;

  useEffect(() => {
    if (serverLiveCaptureId && serverLiveCaptureId !== trackedLiveCaptureId) {
      setTrackedLiveCaptureId(serverLiveCaptureId);
    }
  }, [serverLiveCaptureId, trackedLiveCaptureId]);

  const liveCaptureId = serverLiveCaptureId ?? trackedLiveCaptureId;
  const liveStream = useLiveCaptureStream(liveCaptureId, Boolean(liveCaptureId));

  useEffect(() => {
    if (
      !serverLiveCaptureId &&
      trackedLiveCaptureId &&
      liveStream.captureId === trackedLiveCaptureId &&
      (liveStream.status === 'COMPLETED' || liveStream.status === 'FAILED')
    ) {
      setTrackedLiveCaptureId(undefined);
    }
  }, [serverLiveCaptureId, trackedLiveCaptureId, liveStream.captureId, liveStream.status]);

  const isLiveForCapture = (id: string) =>
    Boolean(
      liveCaptureId &&
        id === liveCaptureId &&
        (serverLiveCaptureId === id ||
          (liveStream.captureId === id &&
            liveStream.status !== 'COMPLETED' &&
            liveStream.status !== 'FAILED')),
    );

  const quickStart = useMutation({
    mutationFn: () =>
      api.startCapture({
        label: `quick-${new Date().toISOString().slice(11, 19).replace(/:/g, '')}`,
        tags: ['quick'],
        durationSeconds: 30,
        sqlFingerprintMode: 'NORMALIZED',
        lockPolling: { enabled: true, intervalMs: 50 },
      }),
    onSuccess: (res) => {
      setSelectedCaptureId(res.captureId);
      void qc.invalidateQueries({ queryKey: ['target-status'] });
      void qc.invalidateQueries({ queryKey: ['captures'] });
      navigate(`/captures/${encodeURIComponent(res.captureId)}/timeline`);
    },
  });

  const quickStop = useMutation({
    mutationFn: api.stopCapture,
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ['target-status'] });
      void qc.invalidateQueries({ queryKey: ['captures'] });
      if (activeCaptureId) {
        void qc.invalidateQueries({ queryKey: ['overview', activeCaptureId] });
      }
    },
  });

  const openLease = (leaseId: number, captureId = activeCaptureId) => {
    if (!captureId) return;
    if (captureId !== selectedCaptureId && !routeCaptureId) {
      setSelectedCaptureId(captureId);
    }
    setInspectorTarget({ captureId, leaseId });
  };

  const handleSelectCapture = (id: string) => {
    setSelectedCaptureId(id);
    setInspectorTarget(null);
    if (routeCaptureId) {
      const section =
        routeSection === 'timeline' || routeSection === 'locks' || routeSection === 'sql'
          ? routeSection
          : 'overview';
      navigate(`/captures/${encodeURIComponent(id)}/${section}`);
    }
  };

  const quickError = quickStart.error ?? quickStop.error;

  return (
    <div className="app-shell">
      <GlobalTopBar
        captures={capturesQuery.data ?? []}
        activeCaptureId={activeCaptureId}
        onSelectCapture={handleSelectCapture}
        targetStatus={targetStatus}
        isCapturing={isCapturing}
        isLiveCaptureActive={Boolean(activeCaptureId && isLiveForCapture(activeCaptureId))}
        onQuickStart={() => quickStart.mutate()}
        onQuickStop={() => quickStop.mutate()}
        busy={quickStart.isPending || quickStop.isPending}
        theme={theme}
        onToggleTheme={() => setTheme((t) => (t === 'dark' ? 'light' : 'dark'))}
      />

      <div className="app-body">
        <SidebarNav activeCaptureId={activeCaptureId} />

        <main className="workspace">
          {quickError && <ErrorBanner error={quickError} />}
          <Routes>
            <Route path="/" element={<Navigate to="/captures" replace />} />
            <Route
              path="/captures"
              element={
                <CaptureControlPage
                  activeCaptureId={activeCaptureId}
                  onSelectCapture={setSelectedCaptureId}
                  onOpenLease={(leaseId, captureId) => openLease(leaseId, captureId)}
                  liveStream={liveStream}
                />
              }
            />
            <Route path="/captures/:id/overview" element={<OverviewPage />} />
            <Route
              path="/captures/:id/timeline"
              element={
                <TimelinePage
                  isLiveForCapture={isLiveForCapture}
                  liveStream={liveStream}
                  selectedLeaseId={inspectorLeaseId}
                  onSelectLease={(leaseId) => openLease(leaseId)}
                />
              }
            />
            <Route
              path="/captures/:id/locks"
              element={<LocksPage onSelectLease={(leaseId) => openLease(leaseId)} />}
            />
            <Route
              path="/captures/:id/sql"
              element={<SqlPage onSelectLease={(leaseId) => openLease(leaseId)} />}
            />
            <Route path="/compare" element={<ComparePage />} />
            <Route path="*" element={<Navigate to="/captures" replace />} />
          </Routes>
        </main>

        <InspectorDrawer
          captureId={activeCaptureId}
          leaseId={inspectorLeaseId}
          isLive={Boolean(activeCaptureId && isLiveForCapture(activeCaptureId))}
          onClose={() => setInspectorTarget(null)}
          onSelectLease={(leaseId) => openLease(leaseId)}
        />
      </div>
    </div>
  );
}

export function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <BrowserRouter>
        <AppShell />
      </BrowserRouter>
    </QueryClientProvider>
  );
}
