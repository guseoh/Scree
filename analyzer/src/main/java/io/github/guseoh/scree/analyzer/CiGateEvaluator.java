package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.CaptureOverview;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Evaluates a CaptureOverview against configurable regression thresholds for CI gating (`scree check`).
 */
public final class CiGateEvaluator {
    private CiGateEvaluator() {}

    public record Thresholds(
            Double maxP95AcquireWaitMs,
            Double maxP95LeaseDurationMs,
            Long maxFailedAcquires,
            Long maxNPlusOneLeases,
            Long maxOsivLeases,
            Long maxLockWaits,
            boolean requireComplete,
            Long maxNPlusOneRequests,
            Long maxPostTxIdleHolds,
            Long maxRepeatedAcquireRequests,
            Long maxConcurrentLeaseRequests,
            Long maxExternalIoInTxCalls
    ) {
        public Thresholds(Double maxP95AcquireWaitMs, Double maxP95LeaseDurationMs, Long maxFailedAcquires,
                          Long maxNPlusOneLeases, Long maxOsivLeases, Long maxLockWaits, boolean requireComplete) {
            this(maxP95AcquireWaitMs, maxP95LeaseDurationMs, maxFailedAcquires, maxNPlusOneLeases,
                    maxOsivLeases, maxLockWaits, requireComplete, null, null, null, null, null);
        }
    }

    public record Violation(String metric, String actual, String threshold, String message) {}

    public record GateResult(
            boolean passed,
            String captureId,
            String label,
            String completeness,
            List<Violation> violations
    ) {}

    public static GateResult evaluate(AnalyzedCapture capture, Thresholds t) {
        return evaluate(capture.overview(), capture, t);
    }

    /** For strict SQL and lock checks pass the full capture so that coverage can be verified. */
    public static GateResult evaluate(CaptureOverview overview, Thresholds t) {
        return evaluate(overview, null, t);
    }

    private static Violation missing(String metric, String reason) {
        return new Violation(metric, "UNAVAILABLE", "OBSERVED", "Insufficient evidence: " + reason);
    }

    private static GateResult evaluate(CaptureOverview overview, AnalyzedCapture capture, Thresholds t) {
        List<Violation> violations = new ArrayList<>();
        if (t.requireComplete()) {
            if ((t.maxP95AcquireWaitMs() != null || t.maxFailedAcquires() != null)
                    && overview.totalAcquireAttempts() == 0) {
                violations.add(missing("acquireAttempts", "no acquisition attempts"));
            }
            if ((t.maxP95LeaseDurationMs() != null || t.maxOsivLeases() != null || t.maxPostTxIdleHolds() != null)
                    && overview.totalLeases() == 0) {
                violations.add(missing("leases", "no leases"));
            }
            if ((t.maxNPlusOneRequests() != null || t.maxRepeatedAcquireRequests() != null
                    || t.maxConcurrentLeaseRequests() != null) && overview.totalRequests() == 0) {
                violations.add(missing("requests", "no HTTP requests"));
            }
            if (t.maxNPlusOneLeases() != null || t.maxNPlusOneRequests() != null) {
                if (capture == null || "OFF".equals(capture.run().sqlFingerprintMode())) {
                    violations.add(missing("sqlFingerprints", "SQL fingerprinting disabled or unverified"));
                } else if (capture.run().sqlAnalysisFailures() > 0 || capture.jdbcOperations().stream()
                        .anyMatch(op -> "JDBC_EXECUTE".equals(op.category()) && op.sqlFingerprint() == null)) {
                    violations.add(missing("sqlFingerprints", "SQL fingerprint coverage is incomplete"));
                } else if (capture.sqlHotspots().isEmpty()) {
                    violations.add(missing("sqlFingerprints", "no fingerprinted SQL executions"));
                }
            }
            if (t.maxLockWaits() != null && (capture == null || capture.lockPollSamples().stream()
                    .noneMatch(poll -> "SUCCESS".equals(poll.outcome())))) {
                violations.add(missing("lockPollSamples", "no successful lock polls"));
            }
        }
        if (t.requireComplete() && !"COMPLETE".equals(overview.completeness())) {
            violations.add(new Violation(
                    "completeness", overview.completeness(), "COMPLETE",
                    "Capture completeness is " + overview.completeness() + " (required COMPLETE)"));
        }
        if (t.maxP95AcquireWaitMs() != null && overview.acquireWaitMs().p95() > t.maxP95AcquireWaitMs()) {
            violations.add(new Violation(
                    "p95AcquireWaitMs",
                    fmtMs(overview.acquireWaitMs().p95()),
                    fmtMs(t.maxP95AcquireWaitMs()),
                    "P95 acquire wait " + fmtMs(overview.acquireWaitMs().p95())
                            + " exceeds threshold " + fmtMs(t.maxP95AcquireWaitMs())));
        }
        if (t.maxP95LeaseDurationMs() != null && overview.leaseDurationMs().p95() > t.maxP95LeaseDurationMs()) {
            violations.add(new Violation(
                    "p95LeaseDurationMs",
                    fmtMs(overview.leaseDurationMs().p95()),
                    fmtMs(t.maxP95LeaseDurationMs()),
                    "P95 lease hold " + fmtMs(overview.leaseDurationMs().p95())
                            + " exceeds threshold " + fmtMs(t.maxP95LeaseDurationMs())));
        }
        if (t.maxFailedAcquires() != null && overview.failedAcquireAttempts() > t.maxFailedAcquires()) {
            violations.add(new Violation(
                    "failedAcquireAttempts",
                    String.valueOf(overview.failedAcquireAttempts()),
                    String.valueOf(t.maxFailedAcquires()),
                    "Failed acquire attempts " + overview.failedAcquireAttempts()
                            + " exceeds threshold " + t.maxFailedAcquires()));
        }
        if (t.maxNPlusOneLeases() != null && overview.nPlusOneSuspectedLeases() > t.maxNPlusOneLeases()) {
            violations.add(new Violation(
                    "nPlusOneSuspectedLeases",
                    String.valueOf(overview.nPlusOneSuspectedLeases()),
                    String.valueOf(t.maxNPlusOneLeases()),
                    "N+1 suspected leases " + overview.nPlusOneSuspectedLeases()
                            + " exceeds threshold " + t.maxNPlusOneLeases()));
        }
        if (t.maxOsivLeases() != null && overview.osivExtendedLeases() > t.maxOsivLeases()) {
            violations.add(new Violation(
                    "osivExtendedLeases",
                    String.valueOf(overview.osivExtendedLeases()),
                    String.valueOf(t.maxOsivLeases()),
                    "OSIV extended leases " + overview.osivExtendedLeases()
                            + " exceeds threshold " + t.maxOsivLeases()));
        }
        if (t.maxNPlusOneRequests() != null && overview.nPlusOneSuspectedRequests() > t.maxNPlusOneRequests()) {
            violations.add(new Violation(
                    "nPlusOneSuspectedRequests",
                    String.valueOf(overview.nPlusOneSuspectedRequests()),
                    String.valueOf(t.maxNPlusOneRequests()),
                    "N+1 suspected requests " + overview.nPlusOneSuspectedRequests()
                            + " exceeds threshold " + t.maxNPlusOneRequests()));
        }
        if (t.maxPostTxIdleHolds() != null && overview.postTxIdleHoldLeases() > t.maxPostTxIdleHolds()) {
            violations.add(new Violation(
                    "postTxIdleHoldLeases",
                    String.valueOf(overview.postTxIdleHoldLeases()),
                    String.valueOf(t.maxPostTxIdleHolds()),
                    "Post-transaction idle holds " + overview.postTxIdleHoldLeases()
                            + " exceeds threshold " + t.maxPostTxIdleHolds()));
        }
        if (t.maxRepeatedAcquireRequests() != null && overview.repeatedAcquireRequests() > t.maxRepeatedAcquireRequests()) {
            violations.add(new Violation(
                    "repeatedAcquireRequests",
                    String.valueOf(overview.repeatedAcquireRequests()),
                    String.valueOf(t.maxRepeatedAcquireRequests()),
                    "Requests borrowing connections repeatedly " + overview.repeatedAcquireRequests()
                            + " exceeds threshold " + t.maxRepeatedAcquireRequests()));
        }
        if (t.maxConcurrentLeaseRequests() != null && overview.concurrentLeaseRequests() > t.maxConcurrentLeaseRequests()) {
            violations.add(new Violation(
                    "concurrentLeaseRequests",
                    String.valueOf(overview.concurrentLeaseRequests()),
                    String.valueOf(t.maxConcurrentLeaseRequests()),
                    "Requests holding several connections at once " + overview.concurrentLeaseRequests()
                            + " exceeds threshold " + t.maxConcurrentLeaseRequests()));
        }
        if (t.maxExternalIoInTxCalls() != null && overview.externalIoInTxCalls() > t.maxExternalIoInTxCalls()) {
            violations.add(new Violation(
                    "externalIoInTxCalls",
                    String.valueOf(overview.externalIoInTxCalls()),
                    String.valueOf(t.maxExternalIoInTxCalls()),
                    "External calls inside a transaction " + overview.externalIoInTxCalls()
                            + " exceeds threshold " + t.maxExternalIoInTxCalls()));
        }
        if (t.maxLockWaits() != null && overview.lockWaitObservations() > t.maxLockWaits()) {
            violations.add(new Violation(
                    "lockWaitObservations",
                    String.valueOf(overview.lockWaitObservations()),
                    String.valueOf(t.maxLockWaits()),
                    "Lock wait observations " + overview.lockWaitObservations()
                            + " exceeds threshold " + t.maxLockWaits()));
        }
        return new GateResult(
                violations.isEmpty(),
                overview.captureId(),
                overview.label(),
                overview.completeness(),
                List.copyOf(violations));
    }

    private static String fmtMs(double ms) {
        return String.format(Locale.ROOT, "%.2f ms", ms);
    }
}
