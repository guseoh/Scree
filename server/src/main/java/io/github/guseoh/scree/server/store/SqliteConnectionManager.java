package io.github.guseoh.scree.server.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Owns the SQLite WAL writer connection and query-only reader pool.
 * Uses a ReentrantReadWriteLock so close() waits for active readers to finish and never
 * interrupts in-flight queries or leaves threads blocked on readerPool.take().
 */
final class SqliteConnectionManager implements AutoCloseable {
    private final Path dbPath;
    private final String jdbcUrl;
    private final int readerPoolSize;
    private final Object writerLock = new Object();
    private final ReentrantReadWriteLock lifecycleLock = new ReentrantReadWriteLock();

    private Connection writer;
    private ArrayBlockingQueue<Connection> readerPool;
    private List<Connection> allReaders = List.of();
    private volatile boolean initialized;

    SqliteConnectionManager(Path dbPath, int readerPoolSize) {
        this.dbPath = Objects.requireNonNull(dbPath, "dbPath").toAbsolutePath();
        this.jdbcUrl = "jdbc:sqlite:" + this.dbPath;
        this.readerPoolSize = Math.max(1, readerPoolSize);
    }

    void initialize() {
        lifecycleLock.writeLock().lock();
        try {
            synchronized (writerLock) {
                if (initialized) {
                    return;
                }
                try {
                    if (dbPath.getParent() != null) {
                        Files.createDirectories(dbPath.getParent());
                    }
                    writer = DriverManager.getConnection(jdbcUrl);
                    applyWriterPragmas(writer);
                    SqliteSchema.createSchemaAndIndexes(writer);

                    List<Connection> created = new ArrayList<>(readerPoolSize);
                    ArrayBlockingQueue<Connection> pool = new ArrayBlockingQueue<>(readerPoolSize);
                    for (int i = 0; i < readerPoolSize; i++) {
                        Connection reader = DriverManager.getConnection(jdbcUrl);
                        applyReaderPragmas(reader);
                        created.add(reader);
                        pool.add(reader);
                    }
                    allReaders = List.copyOf(created);
                    readerPool = pool;
                    initialized = true;
                } catch (IOException | SQLException e) {
                    closeLocked();
                    throw new IllegalStateException("Failed to initialize SQLite WAL capture store at " + dbPath, e);
                }
            }
        } finally {
            lifecycleLock.writeLock().unlock();
        }
    }

    String journalMode() {
        return withReader(conn -> {
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("PRAGMA journal_mode")) {
                return rs.next() ? rs.getString(1) : "";
            }
        });
    }

    void withWriterTx(SqlConsumer action) {
        withWriterTxReturn(conn -> {
            action.accept(conn);
            return null;
        });
    }

    <T> T withWriterTxReturn(SqlFunction<T> action) {
        lifecycleLock.readLock().lock();
        try {
            ensureInitialized();
            synchronized (writerLock) {
                try {
                    writer.setAutoCommit(false);
                    try {
                        T result = action.apply(writer);
                        writer.commit();
                        return result;
                    } catch (Throwable failure) {
                        try {
                            writer.rollback();
                        } catch (SQLException suppressed) {
                            failure.addSuppressed(suppressed);
                        }
                        throw failure;
                    } finally {
                        writer.setAutoCommit(true);
                    }
                } catch (SQLException e) {
                    throw new IllegalStateException("SQLite write transaction failed", e);
                }
            }
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    <T> T withReader(SqlFunction<T> action) {
        lifecycleLock.readLock().lock();
        try {
            ensureInitialized();
            Connection conn;
            try {
                conn = readerPool.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while acquiring SQLite reader connection", e);
            }
            try {
                return action.apply(conn);
            } catch (SQLException e) {
                throw new IllegalStateException("SQLite read query failed", e);
            } finally {
                readerPool.offer(conn);
            }
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    private void ensureInitialized() {
        if (!initialized) {
            throw new IllegalStateException("SqliteCaptureStore has not been initialized");
        }
    }

    @Override
    public void close() {
        lifecycleLock.writeLock().lock();
        try {
            synchronized (writerLock) {
                closeLocked();
            }
        } finally {
            lifecycleLock.writeLock().unlock();
        }
    }

    private void closeLocked() {
        initialized = false;
        if (readerPool != null) {
            readerPool.clear();
        }
        for (Connection reader : allReaders) {
            closeQuietly(reader);
        }
        allReaders = List.of();
        if (writer != null) {
            closeQuietly(writer);
            writer = null;
        }
    }

    private static void applyWriterPragmas(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA journal_mode = WAL");
            stmt.execute("PRAGMA synchronous = NORMAL");
            stmt.execute("PRAGMA busy_timeout = 5000");
            stmt.execute("PRAGMA foreign_keys = ON");
            stmt.execute("PRAGMA cache_size = -64000");
            stmt.execute("PRAGMA temp_store = MEMORY");
        }
    }

    private static void applyReaderPragmas(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA busy_timeout = 5000");
            stmt.execute("PRAGMA query_only = ON");
            stmt.execute("PRAGMA foreign_keys = ON");
        }
    }

    private static void closeQuietly(Connection conn) {
        try {
            conn.close();
        } catch (SQLException ignored) {
            // Best-effort cleanup so Windows releases SQLite WAL file locks.
        }
    }

    static void setNullableString(PreparedStatement ps, int idx, String value) throws SQLException {
        if (value == null) {
            ps.setNull(idx, Types.VARCHAR);
        } else {
            ps.setString(idx, value);
        }
    }

    static void setNullableLong(PreparedStatement ps, int idx, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(idx, Types.BIGINT);
        } else {
            ps.setLong(idx, value);
        }
    }

    static void setNullableInt(PreparedStatement ps, int idx, Integer value) throws SQLException {
        if (value == null) {
            ps.setNull(idx, Types.INTEGER);
        } else {
            ps.setInt(idx, value);
        }
    }

    static Long readNullableLong(ResultSet rs, int idx) throws SQLException {
        long val = rs.getLong(idx);
        return rs.wasNull() ? null : val;
    }

    static Integer readNullableInt(ResultSet rs, int idx) throws SQLException {
        int val = rs.getInt(idx);
        return rs.wasNull() ? null : val;
    }

    @FunctionalInterface
    interface SqlConsumer {
        void accept(Connection conn) throws SQLException;
    }

    @FunctionalInterface
    interface SqlFunction<T> {
        T apply(Connection conn) throws SQLException;
    }
}
