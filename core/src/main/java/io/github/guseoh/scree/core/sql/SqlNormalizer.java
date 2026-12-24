package io.github.guseoh.scree.core.sql;

import io.github.guseoh.scree.core.event.NormalizedSql;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import io.github.guseoh.scree.core.event.SqlKind;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Strips comments and literal values from SQL statements to produce deterministic fingerprints
 * without retaining raw parameters or sensitive literal values.
 */
public final class SqlNormalizer {
    public static final int MAX_TEMPLATE_LENGTH = 512;
    private static final Pattern IN_LIST_PATTERN =
            Pattern.compile("(?i)\\bIN\\s*\\(\\s*\\?(?:\\s*,\\s*\\?)*\\s*\\)");
    private static final HexFormat HEX = HexFormat.of();

    private SqlNormalizer() {}

    public static Optional<NormalizedSql> normalize(String rawSql, SqlFingerprintMode mode) {
        if (mode == null || mode == SqlFingerprintMode.OFF || rawSql == null || rawSql.isBlank()) {
            return Optional.empty();
        }
        String stripped = stripCommentsAndLiterals(rawSql);
        String collapsedIn = IN_LIST_PATTERN.matcher(stripped).replaceAll("IN (?)");
        String normalized = collapseWhitespace(collapsedIn);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        SqlKind kind = classify(normalized);
        String fingerprint = sha256Prefix16(normalized);
        String template = mode == SqlFingerprintMode.HASH_ONLY ? null : truncate(normalized);
        return Optional.of(new NormalizedSql(fingerprint, template, kind));
    }

    private static String stripCommentsAndLiterals(String sql) {
        int len = sql.length();
        StringBuilder out = new StringBuilder(len);
        int i = 0;
        while (i < len) {
            char c = sql.charAt(i);
            // Single-line comment: -- ...
            if (c == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < len && sql.charAt(i) != '\n') {
                    i++;
                }
                out.append(' ');
                continue;
            }
            // Block comment: /* ... */
            if (c == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) {
                    i++;
                }
                i = (i + 1 < len) ? i + 2 : len;
                out.append(' ');
                continue;
            }
            // Single-quoted string literal: '...' with '' or \' escapes
            if (c == '\'') {
                out.append('?');
                i++;
                while (i < len) {
                    char s = sql.charAt(i);
                    if (s == '\\' && i + 1 < len) {
                        i += 2;
                    } else if (s == '\'') {
                        if (i + 1 < len && sql.charAt(i + 1) == '\'') {
                            i += 2;
                        } else {
                            i++;
                            break;
                        }
                    } else {
                        i++;
                    }
                }
                continue;
            }
            // Numeric literal (only when not attached to an identifier char)
            if (isDigit(c) && (i == 0 || !isIdentPart(sql.charAt(i - 1)))) {
                out.append('?');
                if (c == '0' && i + 1 < len && (sql.charAt(i + 1) == 'x' || sql.charAt(i + 1) == 'X')) {
                    i += 2;
                    while (i < len && isHexDigit(sql.charAt(i))) {
                        i++;
                    }
                } else {
                    while (i < len && isDigit(sql.charAt(i))) {
                        i++;
                    }
                    if (i + 1 < len && sql.charAt(i) == '.' && isDigit(sql.charAt(i + 1))) {
                        i++;
                        while (i < len && isDigit(sql.charAt(i))) {
                            i++;
                        }
                    }
                }
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static String collapseWhitespace(String input) {
        StringBuilder out = new StringBuilder(input.length());
        boolean inSpace = true;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!inSpace) {
                    out.append(' ');
                    inSpace = true;
                }
            } else {
                out.append(c);
                inSpace = false;
            }
        }
        int end = out.length();
        while (end > 0 && out.charAt(end - 1) == ' ') {
            end--;
        }
        return out.substring(0, end);
    }

    private static SqlKind classify(String normalized) {
        int space = normalized.indexOf(' ');
        String first = (space < 0 ? normalized : normalized.substring(0, space)).toUpperCase(Locale.ROOT);
        if (first.startsWith("(")) {
            first = first.substring(1);
        }
        return switch (first) {
            case "SELECT", "WITH" -> SqlKind.SELECT;
            case "INSERT", "REPLACE" -> SqlKind.INSERT;
            case "UPDATE" -> SqlKind.UPDATE;
            case "DELETE" -> SqlKind.DELETE;
            case "CREATE", "ALTER", "DROP", "TRUNCATE", "RENAME" -> SqlKind.DDL;
            default -> SqlKind.OTHER;
        };
    }

    private static String truncate(String normalized) {
        return normalized.length() <= MAX_TEMPLATE_LENGTH
                ? normalized
                : normalized.substring(0, MAX_TEMPLATE_LENGTH);
    }

    private static String sha256Prefix16(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HEX.formatHex(hash, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isHexDigit(char c) {
        return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isIdentPart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || isDigit(c) || c == '_' || c == '$';
    }
}
