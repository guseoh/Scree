package io.github.guseoh.scree.server.store;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Facade over SQLite WAL storage delegating connection lifecycle, schema DDL,
 * ingestion writes, and analytical queries to cohesive internal collaborators.
 */
public final class SqliteCaptureStore implements CaptureStore {
    private final SqliteConnectionManager connectionManager;
    private final SqliteIngestDao ingestDao;
    private final SqliteQueryDao queryDao;

    public SqliteCaptureStore(Path dbPath) {
        this(dbPath, 4);
    }

    public SqliteCaptureStore(Path dbPath, int readerPoolSize) {
        this.connectionManager = new SqliteConnectionManager(dbPath, readerPoolSize);
        this.ingestDao = new SqliteIngestDao(connectionManager);
        this.queryDao = new SqliteQueryDao(connectionManager);
    }

    @Override
    public void initialize() {
        connectionManager.initialize();
    }

    public String journalMode() {
        return connectionManager.journalMode();
    }

    @Override
    public void upsertCaptureStart(CaptureStartEvent event, Path eventsPath) {
        ingestDao.upsertCaptureStart(event, eventsPath);
    }

    @Override
    public void saveIngestBatch(String captureId, List<ScreeEvent> events, long nextByteOffset, long lastEventId) {
        ingestDao.saveIngestBatch(captureId, events, nextByteOffset, lastEventId);
    }

    @Override
    public void finalizeCapture(String captureId, AnalyzedCapture analyzed, long finalByteOffset, long lastEventId) {
        ingestDao.finalizeCapture(captureId, analyzed, null, finalByteOffset, lastEventId);
    }

    @Override
    public Optional<IngestCheckpoint> findCheckpoint(String captureId) {
        return queryDao.findCheckpoint(captureId);
    }

    @Override
    public List<CaptureSummaryView> listCaptures(String labelFilter, String tagFilter) {
        return queryDao.listCaptures(labelFilter, tagFilter);
    }

    @Override
    public Optional<CaptureSummaryView> findCapture(String captureId) {
        return queryDao.findCapture(captureId);
    }

    @Override
    public boolean updateCaptureMetadata(String captureId, String label, List<String> tags) {
        return queryDao.updateCaptureMetadata(captureId, label, tags);
    }

    @Override
    public boolean deleteCapture(String captureId) {
        return queryDao.deleteCapture(captureId);
    }

    @Override
    public List<RequestFlow> requestFlow(String captureId, long requestId) {
        return connectionManager.withReader(conn -> RequestFlow.load(conn, captureId, requestId));
    }

    @Override
    public List<PoolWaits.Pool> poolWaits(String captureId) {
        return connectionManager.withReader(conn -> PoolWaits.load(conn, captureId));
    }

    @Override
    public Optional<CaptureOverview> findOverview(String captureId) {
        return queryDao.findOverview(captureId);
    }

    @Override
    public Optional<TimelineView> findTimeline(String captureId, Long fromNanos, Long toNanos,
                                               String routeFilter, String poolFilter, boolean onlyContended, int limit) {
        return queryDao.findTimeline(captureId, fromNanos, toNanos, routeFilter, poolFilter, onlyContended, limit);
    }

    @Override
    public Optional<LeaseDetailView> findLeaseDetail(String captureId, long leaseId) {
        return queryDao.findLeaseDetail(captureId, leaseId);
    }

    @Override
    public Optional<LockContentionView> findLocks(String captureId) {
        return queryDao.findLocks(captureId);
    }

    @Override
    public List<SqlHotspotView> findSqlHotspots(String captureId, String sortBy, int nPlusOneThreshold) {
        return queryDao.findSqlHotspots(captureId, sortBy, nPlusOneThreshold);
    }

    @Override
    public CompareReport compare(String baseCaptureId, String targetCaptureId) {
        return queryDao.compare(baseCaptureId, targetCaptureId);
    }

    @Override
    public Optional<String> exportPerfetto(String captureId) {
        return queryDao.exportPerfetto(captureId);
    }

    @Override
    public AnalyzedCapture reindex(String captureId, Path eventsPath) throws IOException {
        Path abs = eventsPath.toAbsolutePath();
        long fileSize = Files.size(abs);
        AnalyzedCapture analyzed = CaptureAnalyzer.analyzeFile(abs);
        long maxEventId = computeMaxEventId(analyzed);
        // Preserve events_path in SQLite even for captures discovered on startup!
        ingestDao.finalizeCapture(captureId, analyzed, abs, fileSize, maxEventId);
        return analyzed;
    }

    private static long computeMaxEventId(AnalyzedCapture analyzed) {
        long max = 0L;
        for (var op : analyzed.jdbcOperations()) {
            if (op.eventId() > max) {
                max = op.eventId();
            }
        }
        for (var edge : analyzed.lockWaitEdges()) {
            if (edge.edgeId() > max) {
                max = edge.edgeId();
            }
        }
        for (var req : analyzed.requests()) {
            if (req.requestId() > max) {
                max = req.requestId();
            }
        }
        return max;
    }

    @Override
    public void close() {
        connectionManager.close();
    }
}
