package io.github.guseoh.scree.server.store;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

public record RequestFlow(String kind, Long leaseId, Long transactionId, String outcome, long startNanos,
                          long endNanos, String site, String fingerprint) {
    static List<RequestFlow> load(Connection conn, String capture, long request) throws SQLException {
        List<RequestFlow> rows = new ArrayList<>();
        try (var ps = conn.prepareStatement("""
                SELECT 'ACQUIRE', a.lease_id, a.transaction_id, a.outcome, a.start_offset_nanos, a.end_offset_nanos,
                       s.frame, NULL
                FROM acquire_attempts a LEFT JOIN diagnostic_sites s
                  ON s.capture_id=a.capture_id AND s.kind='ACQUIRE' AND s.source_id=a.acquire_attempt_id
                WHERE a.capture_id=?1 AND a.request_id=?2
                UNION ALL
                SELECT 'TX', NULL, transaction_id, outcome, start_offset_nanos, end_offset_nanos, NULL, NULL
                FROM transactions WHERE capture_id=?1 AND request_id=?2
                UNION ALL
                SELECT 'HOLD', lease_id, acquired_transaction_id, lease_status, start_offset_nanos, end_offset_nanos, NULL, NULL
                FROM connection_leases WHERE capture_id=?1 AND acquired_request_id=?2
                UNION ALL
                SELECT o.category, o.lease_id, o.transaction_id, o.outcome, o.start_offset_nanos, o.end_offset_nanos,
                       CASE WHEN o.category='LEASE_RELEASE' THEN l.call_site ELSE s.frame END, o.sql_fingerprint
                FROM jdbc_operations o JOIN connection_leases l ON l.capture_id=o.capture_id AND l.lease_id=o.lease_id
                LEFT JOIN diagnostic_sites s ON s.capture_id=o.capture_id AND s.kind='SQL' AND s.source_id=o.event_id
                WHERE o.capture_id=?1 AND COALESCE(o.request_id,l.acquired_request_id)=?2
                ORDER BY 5, 6 DESC
                """)) {
            ps.setString(1, capture);
            ps.setLong(2, request);
            try (var r = ps.executeQuery()) {
                while (r.next()) rows.add(new RequestFlow(r.getString(1), SqliteConnectionManager.readNullableLong(r, 2),
                        SqliteConnectionManager.readNullableLong(r, 3), r.getString(4), r.getLong(5), r.getLong(6),
                        r.getString(7), r.getString(8)));
            }
        }
        return rows;
    }
}
