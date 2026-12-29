package io.github.guseoh.scree.server.store;

import io.github.guseoh.scree.analyzer.LockCorrelationEngine.LockContentionView;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.CaptureOverview;
import io.github.guseoh.scree.analyzer.model.CompareReport;
import io.github.guseoh.scree.core.event.CaptureStartEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.server.store.StoreModels.CaptureSummaryView;
import io.github.guseoh.scree.server.store.StoreModels.IngestCheckpoint;
import io.github.guseoh.scree.server.store.StoreModels.LeaseDetailView;
import io.github.guseoh.scree.server.store.StoreModels.SqlHotspotView;
import io.github.guseoh.scree.server.store.StoreModels.TimelineView;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/** Storage abstraction decoupling analyzer/API layers from SQLite (replaceable with PostgreSQL later). */
public interface CaptureStore extends AutoCloseable {
    void initialize();

    void upsertCaptureStart(CaptureStartEvent event, Path eventsPath);

    void saveIngestBatch(String captureId, List<ScreeEvent> events, long nextByteOffset, long lastEventId);

    void finalizeCapture(String captureId, AnalyzedCapture analyzed, long finalByteOffset, long lastEventId);

    Optional<IngestCheckpoint> findCheckpoint(String captureId);

    List<CaptureSummaryView> listCaptures(String labelFilter, String tagFilter);

    Optional<CaptureSummaryView> findCapture(String captureId);

    boolean updateCaptureMetadata(String captureId, String label, List<String> tags);

    boolean deleteCapture(String captureId);

    List<RequestFlow> requestFlow(String captureId, long requestId);

    List<PoolWaits.Pool> poolWaits(String captureId);

    Optional<CaptureOverview> findOverview(String captureId);

    default Optional<TimelineView> findTimeline(String captureId, Long fromNanos, Long toNanos,
                                                String routeFilter, boolean onlyContended, int limit) {
        return findTimeline(captureId, fromNanos, toNanos, routeFilter, null, onlyContended, limit);
    }

    Optional<TimelineView> findTimeline(String captureId, Long fromNanos, Long toNanos,
                                        String routeFilter, String poolFilter, boolean onlyContended, int limit);

    Optional<LeaseDetailView> findLeaseDetail(String captureId, long leaseId);

    Optional<LockContentionView> findLocks(String captureId);

    List<SqlHotspotView> findSqlHotspots(String captureId, String sortBy, int nPlusOneThreshold);

    CompareReport compare(String baseCaptureId, String targetCaptureId);

    Optional<String> exportPerfetto(String captureId);

    AnalyzedCapture reindex(String captureId, Path eventsPath) throws IOException;

    @Override
    void close();
}
