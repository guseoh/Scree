package io.github.guseoh.scree.core.sql;

import io.github.guseoh.scree.core.event.NormalizedSql;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import io.github.guseoh.scree.core.event.SqlKind;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class SqlNormalizerTest {
    @Test
    void masksLiteralsAndPreservesIdentifierDigits() {
        String sql = "SELECT col1, v2_name FROM orders_2026 WHERE user_id = 12345 AND email = 'secret@example.com' AND price > 99.50 AND token = 0xDEADBEEF";
        NormalizedSql result = SqlNormalizer.normalize(sql, SqlFingerprintMode.NORMALIZED).orElseThrow();
        assertEquals(SqlKind.SELECT, result.kind());
        assertEquals(16, result.fingerprint().length());
        assertEquals("SELECT col1, v2_name FROM orders_2026 WHERE user_id = ? AND email = ? AND price > ? AND token = ?",
                result.template());
        assertFalse(result.template().contains("12345"));
        assertFalse(result.template().contains("secret@example.com"));
        assertFalse(result.template().contains("DEADBEEF"));
    }

    @Test
    void handlesEscapedQuotesAndComments() {
        String sql = """
                /* leading comment with 'quote' */
                SELECT * FROM notes -- inline comment
                WHERE body = 'it''s a ''test''' AND alt = 'back\\'slash'
                """;
        NormalizedSql result = SqlNormalizer.normalize(sql, SqlFingerprintMode.NORMALIZED).orElseThrow();
        assertEquals("SELECT * FROM notes WHERE body = ? AND alt = ?", result.template());
        assertFalse(result.template().contains("leading"));
        assertFalse(result.template().contains("inline"));
    }

    @Test
    void collapsesVariableInListsToSameFingerprint() {
        NormalizedSql two = SqlNormalizer.normalize(
                "SELECT * FROM order_items WHERE order_id IN (1, 2)", SqlFingerprintMode.NORMALIZED).orElseThrow();
        NormalizedSql five = SqlNormalizer.normalize(
                "SELECT * FROM order_items WHERE order_id in ('a', 'b', 'c', 'd', 'e')",
                SqlFingerprintMode.NORMALIZED).orElseThrow();
        assertEquals(two.fingerprint(), five.fingerprint());
        assertEquals("SELECT * FROM order_items WHERE order_id IN (?)", five.template());
    }

    @Test
    void respectsHashOnlyAndOffModes() {
        String sql = "UPDATE inventory SET qty = 10 WHERE id = 7";
        NormalizedSql full = SqlNormalizer.normalize(sql, SqlFingerprintMode.NORMALIZED).orElseThrow();
        NormalizedSql hashOnly = SqlNormalizer.normalize(sql, SqlFingerprintMode.HASH_ONLY).orElseThrow();
        Optional<NormalizedSql> off = SqlNormalizer.normalize(sql, SqlFingerprintMode.OFF);

        assertEquals(SqlKind.UPDATE, hashOnly.kind());
        assertEquals(full.fingerprint(), hashOnly.fingerprint());
        assertNull(hashOnly.template());
        assertTrue(off.isEmpty());
    }

    @Test
    void classifiesStatementKindsAndTruncatesLongTemplates() {
        assertEquals(SqlKind.INSERT, SqlNormalizer.normalize("INSERT INTO t VALUES (1)", SqlFingerprintMode.NORMALIZED).orElseThrow().kind());
        assertEquals(SqlKind.DELETE, SqlNormalizer.normalize("DELETE FROM t WHERE id = 1", SqlFingerprintMode.NORMALIZED).orElseThrow().kind());
        assertEquals(SqlKind.DDL, SqlNormalizer.normalize("CREATE TABLE t (id INT)", SqlFingerprintMode.NORMALIZED).orElseThrow().kind());
        assertEquals(SqlKind.SELECT, SqlNormalizer.normalize("WITH cte AS (SELECT 1) SELECT * FROM cte", SqlFingerprintMode.NORMALIZED).orElseThrow().kind());
        assertEquals(SqlKind.OTHER, SqlNormalizer.normalize("SET @x = 1", SqlFingerprintMode.NORMALIZED).orElseThrow().kind());

        String longSql = "SELECT " + "col_name, ".repeat(80) + "id FROM huge_table WHERE id = 42";
        NormalizedSql truncated = SqlNormalizer.normalize(longSql, SqlFingerprintMode.NORMALIZED).orElseThrow();
        assertEquals(SqlNormalizer.MAX_TEMPLATE_LENGTH, truncated.template().length());
        assertEquals(16, truncated.fingerprint().length());
    }

    @Test
    void masksMysqlDoubleQuotedStringsHashCommentsScientificNotationAndPreservesBackticks() {
        String sql = """
                # secret hash comment
                SELECT `2025_sales`, `user's_col` FROM orders
                WHERE email = "alice@example.com" AND ratio > 1.5e-10 AND frac = .5 AND big = 1e5
                """;
        NormalizedSql result = SqlNormalizer.normalize(sql, SqlFingerprintMode.NORMALIZED).orElseThrow();
        assertEquals(SqlKind.SELECT, result.kind());
        assertEquals("SELECT `2025_sales`, `user's_col` FROM orders WHERE email = ? AND ratio > ? AND frac = ? AND big = ?",
                result.template());
        assertFalse(result.template().contains("secret"));
        assertFalse(result.template().contains("alice@example.com"));
        assertFalse(result.template().contains("e-10"));
        assertFalse(result.template().contains("e5"));
    }

    @Test
    void classifiesDoubleParenthesizedAndParenAttachedKeywords() {
        assertEquals(SqlKind.SELECT,
                SqlNormalizer.normalize("((SELECT 1))", SqlFingerprintMode.NORMALIZED).orElseThrow().kind());
        assertEquals(SqlKind.SELECT,
                SqlNormalizer.normalize("SELECT(1)", SqlFingerprintMode.NORMALIZED).orElseThrow().kind());
    }
}
