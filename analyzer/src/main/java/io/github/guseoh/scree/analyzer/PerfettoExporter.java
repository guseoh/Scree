package io.github.guseoh.scree.analyzer;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.ConnectionLeaseRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LeaseTimeSliceRecord;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Exports an analyzed capture to Perfetto Trace Event Format JSON as a secondary view. */
public final class PerfettoExporter {
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    private PerfettoExporter() {}

    public static String export(AnalyzedCapture capture) {
        return export(capture.leases(), capture.timeSlices());
    }

    public static String export(List<ConnectionLeaseRecord> leases, List<LeaseTimeSliceRecord> timeSlices) {
        List<PerfettoEvent> traceEvents = new ArrayList<>();
        int pid = 1;
        Map<Long, List<LeaseTimeSliceRecord>> slicesByLease = new LinkedHashMap<>();
        for (LeaseTimeSliceRecord slice : timeSlices) {
            slicesByLease.computeIfAbsent(slice.leaseId(), ignored -> new ArrayList<>()).add(slice);
        }
        for (ConnectionLeaseRecord lease : leases) {
            long tid = lease.mysqlConnectionId() != null ? lease.mysqlConnectionId() : 0L;
            String label = lease.routeTemplate() != null
                    ? "Lease#" + lease.leaseId() + " " + lease.routeTemplate()
                    : "Lease#" + lease.leaseId();
            traceEvents.add(new PerfettoEvent(
                    label,
                    "lease",
                    "X",
                    pid,
                    tid,
                    lease.startOffsetNanos() / 1_000.0,
                    lease.durationNanos() / 1_000.0,
                    new PerfettoLeaseArgs(lease.leaseId(), lease.leaseStatus(), lease.osivExtended(), lease.hasLockWait())
            ));

            for (LeaseTimeSliceRecord slice : slicesByLease.getOrDefault(lease.leaseId(), List.of())) {
                traceEvents.add(new PerfettoEvent(
                        slice.attribution().name(),
                        "attribution",
                        "X",
                        pid,
                        tid,
                        slice.startOffsetNanos() / 1_000.0,
                        slice.durationNanos() / 1_000.0,
                        null
                ));
            }
        }
        return MAPPER.writeValueAsString(new PerfettoTrace(traceEvents));
    }

    public record PerfettoTrace(List<PerfettoEvent> traceEvents) {}

    public record PerfettoEvent(
            String name,
            String cat,
            String ph,
            int pid,
            long tid,
            double ts,
            double dur,
            PerfettoLeaseArgs args
    ) {}

    public record PerfettoLeaseArgs(
            long leaseId,
            String status,
            boolean osivExtended,
            boolean hasLockWait
    ) {}
}
