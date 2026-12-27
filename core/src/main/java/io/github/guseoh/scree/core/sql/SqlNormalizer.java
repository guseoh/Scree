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
 * Handles MySQL single/double-quoted strings, backtick identifiers, --/# comments, block comments,
 * hex literals, leading-dot decimals, and scientific notation.
 */
public final class SqlNormalizer {
    /** Hard upper bound for a normalized template, protecting memory from generated bulk statements. */
    public static final int MAX_TEMPLATE_LENGTH = 16_384;
    // Possessive "*+": a greedy group keeps one backtracking frame per element, so an IN list with
    // about 10,000 values overflowed the caller's stack and failed the observed application's request.
    private static final Pattern IN_LIST_PATTERN =
            Pattern.compile("(?i)\\bIN\\s*\\(\\s*\\?(?:\\s*,\\s*\\?)*+\\s*\\)");
    private static final HexFormat HEX = HexFormat.of();
    private static final ThreadLocal<MessageDigest> SHA256 = ThreadLocal.withInitial(() -> {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    });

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
            // Single-line comment: -- ... or MySQL # ...
            if ((c == '-' && i + 1 < len && sql.charAt(i + 1) == '-') || c == '#') {
                i += (c == '#') ? 1 : 2;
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
            // Backtick-quoted MySQL identifier: `...` with `` escape (preserve verbatim)
            if (c == '`') {
                out.append(c);
                i++;
                while (i < len) {
                    char b = sql.charAt(i);
                    out.append(b);
                    if (b == '`') {
                        if (i + 1 < len && sql.charAt(i + 1) == '`') {
                            out.append('`');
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
            // Single-quoted ('...') or MySQL double-quoted ("...") string literal
            if (c == '\'' || c == '"') {
                out.append('?');
                i = skipQuotedLiteral(sql, i + 1, c);
                continue;
            }
            // Leading-dot decimal literal: .5, .25e-3 (when not preceded by identifier char)
            if (c == '.' && i + 1 < len && isDigit(sql.charAt(i + 1))
                    && (i == 0 || !isIdentPart(sql.charAt(i - 1)))) {
                out.append('?');
                i++;
                while (i < len && isDigit(sql.charAt(i))) {
                    i++;
                }
                i = skipExponent(sql, i);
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
                    i = skipExponent(sql, i);
                }
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static int skipQuotedLiteral(String sql, int start, char quote) {
        int len = sql.length();
        int i = start;
        while (i < len) {
            char s = sql.charAt(i);
            if (s == '\\' && i + 1 < len) {
                i += 2;
            } else if (s == quote) {
                if (i + 1 < len && sql.charAt(i + 1) == quote) {
                    i += 2;
                } else {
                    i++;
                    break;
                }
            } else {
                i++;
            }
        }
        return i;
    }

    private static int skipExponent(String sql, int pos) {
        int len = sql.length();
        if (pos < len && (sql.charAt(pos) == 'e' || sql.charAt(pos) == 'E')) {
            int j = pos + 1;
            if (j < len && (sql.charAt(j) == '+' || sql.charAt(j) == '-')) {
                j++;
            }
            if (j < len && isDigit(sql.charAt(j))) {
                j++;
                while (j < len && isDigit(sql.charAt(j))) {
                    j++;
                }
                return j;
            }
        }
        return pos;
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
        int len = normalized.length();
        int i = 0;
        while (i < len && (normalized.charAt(i) == '(' || Character.isWhitespace(normalized.charAt(i)))) {
            i++;
        }
        int start = i;
        while (i < len && isAsciiLetter(normalized.charAt(i))) {
            i++;
        }
        if (i == start) {
            return SqlKind.OTHER;
        }
        String first = normalized.substring(start, i).toUpperCase(Locale.ROOT);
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
        MessageDigest digest = SHA256.get();
        digest.reset();
        byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
        return HEX.formatHex(hash, 0, 8);
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isHexDigit(char c) {
        return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isIdentPart(char c) {
        return isAsciiLetter(c) || isDigit(c) || c == '_' || c == '$';
    }
}
