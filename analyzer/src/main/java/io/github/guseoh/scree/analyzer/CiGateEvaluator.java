package io.github.guseoh.scree.analyzer;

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
            boolean requireComplete
    ) {}

    public record Violation(String metric, String actual, String threshold, String message) {}

    public record GateResult(
            boolean passed,
            String captureId,
            String label,
            String completeness,
            List<Violation> violations
    ) {}

    public static GateResult evaluate(CaptureOverview overview, Thresholds t) {
        List<Violation> violations = new ArrayList<>();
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
