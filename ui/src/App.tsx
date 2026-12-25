import { useEffect, useState } from 'react';
import { QueryClient, QueryClientProvider, useMutation, useQueryClient } from '@tanstack/react-query';
import { BrowserRouter, Navigate, Route, Routes, useMatch, useNavigate } from 'react-router-dom';
import { api } from './api/client';
import { useCaptures, useTargetStatus } from './api/queries';
import { GlobalTopBar } from './components/layout/GlobalTopBar';
import { InspectorDrawer } from './components/layout/InspectorDrawer';
import { SidebarNav } from './components/layout/SidebarNav';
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
  const matchCap = useMatch('/captures/:id/*');
  const capturesQuery = useCaptures();
  const targetQuery = useTargetStatus(2000);

  const [selectedCaptureId, setSelectedCaptureId] = useState<string | undefined>(undefined);
  const [inspectorLeaseId, setInspectorLeaseId] = useState<number | null>(null);
  const [theme, setTheme] = useState<'dark' | 'light'>(() =>
    document.documentElement.getAttribute('data-theme') === 'light' ? 'light' : 'dark',
  );

  const routeCaptureId = matchCap?.params.id;
  const activeCaptureId = routeCaptureId ?? selectedCaptureId ?? capturesQuery.data?.[0]?.captureId;

  useEffect(() => {
    if (routeCaptureId && routeCaptureId !== selectedCaptureId) {
      setSelectedCaptureId(routeCaptureId);
    }
  }, [routeCaptureId, selectedCaptureId]);

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', theme);
  }, [theme]);

  const targetStatus = targetQuery.data;
  const isCapturing = targetStatus?.status?.state === 'CAPTURING';
  const liveCaptureId = isCapturing ? targetStatus?.status?.currentCapture?.captureId : undefined;

  const liveStream = useLiveCaptureStream(liveCaptureId, Boolean(liveCaptureId));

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

  const handleSelectCapture = (id: string) => {
    setSelectedCaptureId(id);
    setInspectorLeaseId(null);
    if (routeCaptureId) {
      navigate(`/captures/${encodeURIComponent(id)}/overview`);
    }
  };

  return (
    <div className="app-shell">
      <GlobalTopBar
        captures={capturesQuery.data ?? []}
        activeCaptureId={activeCaptureId}
        onSelectCapture={handleSelectCapture}
        targetStatus={targetStatus}
        isCapturing={isCapturing}
        onQuickStart={() => quickStart.mutate()}
        onQuickStop={() => quickStop.mutate()}
        busy={quickStart.isPending || quickStop.isPending}
        theme={theme}
        onToggleTheme={() => setTheme((t) => (t === 'dark' ? 'light' : 'dark'))}
      />

      <div className="app-body">
        <SidebarNav activeCaptureId={activeCaptureId} />

        <main className="workspace">
          <Routes>
            <Route path="/" element={<Navigate to="/captures" replace />} />
            <Route
              path="/captures"
              element={
                <CaptureControlPage
                  activeCaptureId={activeCaptureId}
                  onSelectCapture={setSelectedCaptureId}
                  onOpenLease={setInspectorLeaseId}
                  liveStream={liveStream}
                />
              }
            />
            <Route path="/captures/:id/overview" element={<OverviewPage />} />
            <Route
              path="/captures/:id/timeline"
              element={
                <TimelinePage
                  isLiveForCapture={(id) => Boolean(liveCaptureId && id === liveCaptureId)}
                  liveStream={liveStream}
                  selectedLeaseId={inspectorLeaseId}
                  onSelectLease={setInspectorLeaseId}
                />
              }
            />
            <Route
              path="/captures/:id/locks"
              element={<LocksPage onSelectLease={setInspectorLeaseId} />}
            />
            <Route
              path="/captures/:id/sql"
              element={<SqlPage onSelectLease={setInspectorLeaseId} />}
            />
            <Route path="/compare" element={<ComparePage />} />
            <Route path="*" element={<Navigate to="/captures" replace />} />
          </Routes>
        </main>

        <InspectorDrawer
          captureId={activeCaptureId}
          leaseId={inspectorLeaseId}
          onClose={() => setInspectorLeaseId(null)}
          onSelectLease={setInspectorLeaseId}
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
