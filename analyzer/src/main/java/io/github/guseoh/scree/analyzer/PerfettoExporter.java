package io.github.guseoh.scree.analyzer;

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
    private static final JsonMapper MAPPER = new JsonMapper();

    private PerfettoExporter() {}

    public static String export(AnalyzedCapture capture) {
        List<Map<String, Object>> traceEvents = new ArrayList<>();
        int pid = 1;
        Map<Long, List<LeaseTimeSliceRecord>> slicesByLease = new LinkedHashMap<>();
        for (LeaseTimeSliceRecord slice : capture.timeSlices()) {
            slicesByLease.computeIfAbsent(slice.leaseId(), ignored -> new ArrayList<>()).add(slice);
        }
        for (ConnectionLeaseRecord lease : capture.leases()) {
            long tid = lease.mysqlConnectionId() != null ? lease.mysqlConnectionId() : 0L;
            String label = lease.routeTemplate() != null
                    ? "Lease#" + lease.leaseId() + " " + lease.routeTemplate()
                    : "Lease#" + lease.leaseId();
            Map<String, Object> leaseEvent = new LinkedHashMap<>();
            leaseEvent.put("name", label);
            leaseEvent.put("cat", "lease");
            leaseEvent.put("ph", "X");
            leaseEvent.put("pid", pid);
            leaseEvent.put("tid", tid);
            leaseEvent.put("ts", lease.startOffsetNanos() / 1_000.0);
            leaseEvent.put("dur", lease.durationNanos() / 1_000.0);
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("leaseId", lease.leaseId());
            args.put("status", lease.leaseStatus());
            args.put("osivExtended", lease.osivExtended());
            args.put("hasLockWait", lease.hasLockWait());
            leaseEvent.put("args", args);
            traceEvents.add(leaseEvent);

            for (LeaseTimeSliceRecord slice : slicesByLease.getOrDefault(lease.leaseId(), List.of())) {
                Map<String, Object> sliceEvent = new LinkedHashMap<>();
                sliceEvent.put("name", slice.attribution().name());
                sliceEvent.put("cat", "attribution");
                sliceEvent.put("ph", "X");
                sliceEvent.put("pid", pid);
                sliceEvent.put("tid", tid);
                sliceEvent.put("ts", slice.startOffsetNanos() / 1_000.0);
                sliceEvent.put("dur", slice.durationNanos() / 1_000.0);
                traceEvents.add(sliceEvent);
            }
        }
        return MAPPER.writeValueAsString(Map.of("traceEvents", traceEvents));
    }
}
