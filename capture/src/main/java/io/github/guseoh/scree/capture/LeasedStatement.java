package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.NormalizedSql;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** Concrete zero-reflection delegating Statement wrapper tracking addBatch(String) SQL. */
class LeasedStatement implements Statement {
    final Statement delegate;
    final JdbcLease lease;
    final Connection appConnection;
    NormalizedSql lastBatchSql;
    private MeasuredResultSet currentRows;

    final java.sql.ResultSet rows(java.sql.ResultSet raw) {
        if (raw == null) {
            currentRows = null;
            return null;
        }
        if (currentRows != null && currentRows.delegate == raw) return currentRows;
        if (!Boolean.getBoolean("scree.resultSet")) return raw;
        currentRows = new MeasuredResultSet(raw, this);
        return currentRows;
    }

    LeasedStatement(Statement delegate, JdbcLease lease, Connection appConnection) {
        this.delegate = delegate;
        this.lease = lease;
        this.appConnection = appConnection;
    }

    @Override public <T> T unwrap(Class<T> iface) throws SQLException {
        return iface.isInstance(this) ? iface.cast(this) : delegate.unwrap(iface);
    }
    @Override public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || delegate.isWrapperFor(iface);
    }
    @Override public java.sql.ResultSet executeQuery(java.lang.String p0) throws java.sql.SQLException {
        NormalizedSql sql = lease.normalizeSql(p0);
        return rows(lease.observe("JDBC_EXECUTE", "executeQuery", 1, sql, () -> delegate.executeQuery(p0)));
    }
    @Override public int executeUpdate(java.lang.String p0) throws java.sql.SQLException {
        NormalizedSql sql = lease.normalizeSql(p0);
        return lease.observe("JDBC_EXECUTE", "executeUpdate", 1, sql, () -> delegate.executeUpdate(p0));
    }
    @Override public void close() throws java.sql.SQLException { delegate.close(); }
    @Override public int getMaxFieldSize() throws java.sql.SQLException { return delegate.getMaxFieldSize(); }
    @Override public void setMaxFieldSize(int p0) throws java.sql.SQLException { delegate.setMaxFieldSize(p0); }
    @Override public int getMaxRows() throws java.sql.SQLException { return delegate.getMaxRows(); }
    @Override public void setMaxRows(int p0) throws java.sql.SQLException { delegate.setMaxRows(p0); }
    @Override public void setEscapeProcessing(boolean p0) throws java.sql.SQLException { delegate.setEscapeProcessing(p0); }
    @Override public int getQueryTimeout() throws java.sql.SQLException { return delegate.getQueryTimeout(); }
    @Override public void setQueryTimeout(int p0) throws java.sql.SQLException { delegate.setQueryTimeout(p0); }
    @Override public void cancel() throws java.sql.SQLException { delegate.cancel(); }
    @Override public java.sql.SQLWarning getWarnings() throws java.sql.SQLException { return delegate.getWarnings(); }
    @Override public void clearWarnings() throws java.sql.SQLException { delegate.clearWarnings(); }
    @Override public void setCursorName(java.lang.String p0) throws java.sql.SQLException { delegate.setCursorName(p0); }
    @Override public boolean execute(java.lang.String p0) throws java.sql.SQLException {
        NormalizedSql sql = lease.normalizeSql(p0);
        return lease.observe("JDBC_EXECUTE", "execute", 1, sql, () -> delegate.execute(p0));
    }
    @Override public java.sql.ResultSet getResultSet() throws java.sql.SQLException { return rows(delegate.getResultSet()); }
    @Override public int getUpdateCount() throws java.sql.SQLException { return delegate.getUpdateCount(); }
    @Override public boolean getMoreResults() throws java.sql.SQLException { return delegate.getMoreResults(); }
    @Override public void setFetchDirection(int p0) throws java.sql.SQLException { delegate.setFetchDirection(p0); }
    @Override public int getFetchDirection() throws java.sql.SQLException { return delegate.getFetchDirection(); }
    @Override public void setFetchSize(int p0) throws java.sql.SQLException { delegate.setFetchSize(p0); }
    @Override public int getFetchSize() throws java.sql.SQLException { return delegate.getFetchSize(); }
    @Override public int getResultSetConcurrency() throws java.sql.SQLException { return delegate.getResultSetConcurrency(); }
    @Override public int getResultSetType() throws java.sql.SQLException { return delegate.getResultSetType(); }
    @Override public void addBatch(java.lang.String p0) throws java.sql.SQLException {
        lastBatchSql = lease.normalizeSql(p0);
        delegate.addBatch(p0);
    }
    @Override public void clearBatch() throws java.sql.SQLException {
        lastBatchSql = null;
        delegate.clearBatch();
    }
    @Override public int[] executeBatch() throws java.sql.SQLException {
        NormalizedSql sql = lastBatchSql;
        lastBatchSql = null;
        return lease.observe("JDBC_EXECUTE", "executeBatch", 0, sql, () -> delegate.executeBatch());
    }
    @Override public java.sql.Connection getConnection() throws java.sql.SQLException {
        Connection c = delegate.getConnection();
        return c == lease.rawConnection() ? appConnection : c;
    }
    @Override public boolean getMoreResults(int p0) throws java.sql.SQLException { return delegate.getMoreResults(p0); }
    @Override public java.sql.ResultSet getGeneratedKeys() throws java.sql.SQLException { return delegate.getGeneratedKeys(); }
    @Override public int executeUpdate(java.lang.String p0, int p1) throws java.sql.SQLException {
        NormalizedSql sql = lease.normalizeSql(p0);
        return lease.observe("JDBC_EXECUTE", "executeUpdate", 2, sql, () -> delegate.executeUpdate(p0, p1));
    }
    @Override public int executeUpdate(java.lang.String p0, int[] p1) throws java.sql.SQLException {
        NormalizedSql sql = lease.normalizeSql(p0);
        return lease.observe("JDBC_EXECUTE", "executeUpdate", 2, sql, () -> delegate.executeUpdate(p0, p1));
    }
    @Override public int executeUpdate(java.lang.String p0, java.lang.String[] p1) throws java.sql.SQLException {
        NormalizedSql sql = lease.normalizeSql(p0);
        return lease.observe("JDBC_EXECUTE", "executeUpdate", 2, sql, () -> delegate.executeUpdate(p0, p1));
    }
    @Override public boolean execute(java.lang.String p0, int p1) throws java.sql.SQLException {
        NormalizedSql sql = lease.normalizeSql(p0);
        return lease.observe("JDBC_EXECUTE", "execute", 2, sql, () -> delegate.execute(p0, p1));
    }
    @Override public boolean execute(java.lang.String p0, int[] p1) throws java.sql.SQLException {
        NormalizedSql sql = lease.normalizeSql(p0);
        return lease.observe("JDBC_EXECUTE", "execute", 2, sql, () -> delegate.execute(p0, p1));
    }
    @Override public boolean execute(java.lang.String p0, java.lang.String[] p1) throws java.sql.SQLException {
        NormalizedSql sql = lease.normalizeSql(p0);
        return lease.observe("JDBC_EXECUTE", "execute", 2, sql, () -> delegate.execute(p0, p1));
    }
    @Override public int getResultSetHoldability() throws java.sql.SQLException { return delegate.getResultSetHoldability(); }
    @Override public boolean isClosed() throws java.sql.SQLException { return delegate.isClosed(); }
    @Override public void setPoolable(boolean p0) throws java.sql.SQLException { delegate.setPoolable(p0); }
    @Override public boolean isPoolable() throws java.sql.SQLException { return delegate.isPoolable(); }
    @Override public void closeOnCompletion() throws java.sql.SQLException { delegate.closeOnCompletion(); }
    @Override public boolean isCloseOnCompletion() throws java.sql.SQLException { return delegate.isCloseOnCompletion(); }
    @Override public long getLargeUpdateCount() throws java.sql.SQLException { return delegate.getLargeUpdateCount(); }
    @Override public void setLargeMaxRows(long p0) throws java.sql.SQLException { delegate.setLargeMaxRows(p0); }
    @Override public long getLargeMaxRows() throws java.sql.SQLException { return delegate.getLargeMaxRows(); }
    @Override public long[] executeLargeBatch() throws java.sql.SQLException {
        NormalizedSql sql = lastBatchSql;
        lastBatchSql = null;
        return lease.observe("JDBC_EXECUTE", "executeLargeBatch", 0, sql, () -> delegate.executeLargeBatch());
    }
    @Override public long executeLargeUpdate(java.lang.String p0) throws java.sql.SQLException {
        NormalizedSql sql = lease.normalizeSql(p0);
        return lease.observe("JDBC_EXECUTE", "executeLargeUpdate", 1, sql, () -> delegate.executeLargeUpdate(p0));
    }
    @Override public long executeLargeUpdate(java.lang.String p0, int p1) throws java.sql.SQLException {
        NormalizedSql sql = lease.normalizeSql(p0);
        return lease.observe("JDBC_EXECUTE", "executeLargeUpdate", 2, sql, () -> delegate.executeLargeUpdate(p0, p1));
    }
    @Override public long executeLargeUpdate(java.lang.String p0, int[] p1) throws java.sql.SQLException {
        NormalizedSql sql = lease.normalizeSql(p0);
        return lease.observe("JDBC_EXECUTE", "executeLargeUpdate", 2, sql, () -> delegate.executeLargeUpdate(p0, p1));
    }
    @Override public long executeLargeUpdate(java.lang.String p0, java.lang.String[] p1) throws java.sql.SQLException {
        NormalizedSql sql = lease.normalizeSql(p0);
        return lease.observe("JDBC_EXECUTE", "executeLargeUpdate", 2, sql, () -> delegate.executeLargeUpdate(p0, p1));
    }
    @Override public java.lang.String enquoteLiteral(java.lang.String p0) throws java.sql.SQLException { return delegate.enquoteLiteral(p0); }
    @Override public java.lang.String enquoteIdentifier(java.lang.String p0, boolean p1) throws java.sql.SQLException { return delegate.enquoteIdentifier(p0, p1); }
    @Override public boolean isSimpleIdentifier(java.lang.String p0) throws java.sql.SQLException { return delegate.isSimpleIdentifier(p0); }
    @Override public java.lang.String enquoteNCharLiteral(java.lang.String p0) throws java.sql.SQLException { return delegate.enquoteNCharLiteral(p0); }
}
