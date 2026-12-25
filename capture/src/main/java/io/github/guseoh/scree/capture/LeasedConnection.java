package io.github.guseoh.scree.capture;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;

/** Concrete zero-reflection delegating Connection wrapper for JdbcLease. */
final class LeasedConnection implements Connection {
    private final Connection delegate;
    private final JdbcLease lease;

    LeasedConnection(Connection delegate, JdbcLease lease) {
        this.delegate = delegate;
        this.lease = lease;
    }

    @Override public <T> T unwrap(Class<T> iface) throws SQLException {
        return iface.isInstance(this) ? iface.cast(this) : delegate.unwrap(iface);
    }
    @Override public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || delegate.isWrapperFor(iface);
    }
    @Override public java.sql.Statement createStatement() throws java.sql.SQLException {
        Statement st = lease.observe("JDBC_OTHER", "createStatement", 0, null, () -> delegate.createStatement());
        return lease.wrapStatement(st, this);
    }
    @Override public java.sql.PreparedStatement prepareStatement(java.lang.String p0) throws java.sql.SQLException {
        PreparedStatement st = lease.observe("JDBC_OTHER", "prepareStatement", 1, null, () -> delegate.prepareStatement(p0));
        return lease.wrapPrepared(st, this, p0);
    }
    @Override public java.sql.CallableStatement prepareCall(java.lang.String p0) throws java.sql.SQLException {
        CallableStatement st = lease.observe("JDBC_OTHER", "prepareCall", 1, null, () -> delegate.prepareCall(p0));
        return lease.wrapCallable(st, this, p0);
    }
    @Override public java.lang.String nativeSQL(java.lang.String p0) throws java.sql.SQLException { return delegate.nativeSQL(p0); }
    @Override public void setAutoCommit(boolean p0) throws java.sql.SQLException {
        lease.observeVoid("JDBC_OTHER", "setAutoCommit", 1, null, () -> delegate.setAutoCommit(p0));
    }
    @Override public boolean getAutoCommit() throws java.sql.SQLException { return delegate.getAutoCommit(); }
    @Override public void commit() throws java.sql.SQLException {
        lease.observeVoid("JDBC_COMMIT", "commit", 0, null, delegate::commit);
    }
    @Override public void rollback() throws java.sql.SQLException {
        lease.observeVoid("JDBC_ROLLBACK", "rollback", 0, null, () -> delegate.rollback());
    }
    @Override public void close() throws java.sql.SQLException {
        lease.observeVoid("LEASE_RELEASE", "close", 0, null, delegate::close);
    }
    @Override public boolean isClosed() throws java.sql.SQLException { return delegate.isClosed(); }
    @Override public java.sql.DatabaseMetaData getMetaData() throws java.sql.SQLException { return delegate.getMetaData(); }
    @Override public void setReadOnly(boolean p0) throws java.sql.SQLException {
        lease.observeVoid("JDBC_OTHER", "setReadOnly", 1, null, () -> delegate.setReadOnly(p0));
    }
    @Override public boolean isReadOnly() throws java.sql.SQLException { return delegate.isReadOnly(); }
    @Override public void setCatalog(java.lang.String p0) throws java.sql.SQLException { delegate.setCatalog(p0); }
    @Override public java.lang.String getCatalog() throws java.sql.SQLException { return delegate.getCatalog(); }
    @Override public void setTransactionIsolation(int p0) throws java.sql.SQLException {
        lease.observeVoid("JDBC_OTHER", "setTransactionIsolation", 1, null, () -> delegate.setTransactionIsolation(p0));
    }
    @Override public int getTransactionIsolation() throws java.sql.SQLException { return delegate.getTransactionIsolation(); }
    @Override public java.sql.SQLWarning getWarnings() throws java.sql.SQLException { return delegate.getWarnings(); }
    @Override public void clearWarnings() throws java.sql.SQLException { delegate.clearWarnings(); }
    @Override public java.sql.Statement createStatement(int p0, int p1) throws java.sql.SQLException {
        Statement st = lease.observe("JDBC_OTHER", "createStatement", 2, null, () -> delegate.createStatement(p0, p1));
        return lease.wrapStatement(st, this);
    }
    @Override public java.sql.PreparedStatement prepareStatement(java.lang.String p0, int p1, int p2) throws java.sql.SQLException {
        PreparedStatement st = lease.observe("JDBC_OTHER", "prepareStatement", 3, null, () -> delegate.prepareStatement(p0, p1, p2));
        return lease.wrapPrepared(st, this, p0);
    }
    @Override public java.sql.CallableStatement prepareCall(java.lang.String p0, int p1, int p2) throws java.sql.SQLException {
        CallableStatement st = lease.observe("JDBC_OTHER", "prepareCall", 3, null, () -> delegate.prepareCall(p0, p1, p2));
        return lease.wrapCallable(st, this, p0);
    }
    @Override public java.util.Map<java.lang.String, java.lang.Class<?>> getTypeMap() throws java.sql.SQLException { return delegate.getTypeMap(); }
    @Override public void setTypeMap(java.util.Map<java.lang.String, java.lang.Class<?>> p0) throws java.sql.SQLException { delegate.setTypeMap(p0); }
    @Override public void setHoldability(int p0) throws java.sql.SQLException { delegate.setHoldability(p0); }
    @Override public int getHoldability() throws java.sql.SQLException { return delegate.getHoldability(); }
    @Override public java.sql.Savepoint setSavepoint() throws java.sql.SQLException {
        return lease.observe("JDBC_OTHER", "setSavepoint", 0, null, () -> delegate.setSavepoint());
    }
    @Override public java.sql.Savepoint setSavepoint(java.lang.String p0) throws java.sql.SQLException {
        return lease.observe("JDBC_OTHER", "setSavepoint", 1, null, () -> delegate.setSavepoint(p0));
    }
    @Override public void rollback(java.sql.Savepoint p0) throws java.sql.SQLException {
        lease.observeVoid("JDBC_ROLLBACK", "rollback", 1, null, () -> delegate.rollback(p0));
    }
    @Override public void releaseSavepoint(java.sql.Savepoint p0) throws java.sql.SQLException {
        lease.observeVoid("JDBC_OTHER", "releaseSavepoint", 1, null, () -> delegate.releaseSavepoint(p0));
    }
    @Override public java.sql.Statement createStatement(int p0, int p1, int p2) throws java.sql.SQLException {
        Statement st = lease.observe("JDBC_OTHER", "createStatement", 3, null, () -> delegate.createStatement(p0, p1, p2));
        return lease.wrapStatement(st, this);
    }
    @Override public java.sql.PreparedStatement prepareStatement(java.lang.String p0, int p1, int p2, int p3) throws java.sql.SQLException {
        PreparedStatement st = lease.observe("JDBC_OTHER", "prepareStatement", 4, null, () -> delegate.prepareStatement(p0, p1, p2, p3));
        return lease.wrapPrepared(st, this, p0);
    }
    @Override public java.sql.CallableStatement prepareCall(java.lang.String p0, int p1, int p2, int p3) throws java.sql.SQLException {
        CallableStatement st = lease.observe("JDBC_OTHER", "prepareCall", 4, null, () -> delegate.prepareCall(p0, p1, p2, p3));
        return lease.wrapCallable(st, this, p0);
    }
    @Override public java.sql.PreparedStatement prepareStatement(java.lang.String p0, int p1) throws java.sql.SQLException {
        PreparedStatement st = lease.observe("JDBC_OTHER", "prepareStatement", 2, null, () -> delegate.prepareStatement(p0, p1));
        return lease.wrapPrepared(st, this, p0);
    }
    @Override public java.sql.PreparedStatement prepareStatement(java.lang.String p0, int[] p1) throws java.sql.SQLException {
        PreparedStatement st = lease.observe("JDBC_OTHER", "prepareStatement", 2, null, () -> delegate.prepareStatement(p0, p1));
        return lease.wrapPrepared(st, this, p0);
    }
    @Override public java.sql.PreparedStatement prepareStatement(java.lang.String p0, java.lang.String[] p1) throws java.sql.SQLException {
        PreparedStatement st = lease.observe("JDBC_OTHER", "prepareStatement", 2, null, () -> delegate.prepareStatement(p0, p1));
        return lease.wrapPrepared(st, this, p0);
    }
    @Override public java.sql.Clob createClob() throws java.sql.SQLException { return delegate.createClob(); }
    @Override public java.sql.Blob createBlob() throws java.sql.SQLException { return delegate.createBlob(); }
    @Override public java.sql.NClob createNClob() throws java.sql.SQLException { return delegate.createNClob(); }
    @Override public java.sql.SQLXML createSQLXML() throws java.sql.SQLException { return delegate.createSQLXML(); }
    @Override public boolean isValid(int p0) throws java.sql.SQLException { return delegate.isValid(p0); }
    @Override public void setClientInfo(java.lang.String p0, java.lang.String p1) throws java.sql.SQLClientInfoException { delegate.setClientInfo(p0, p1); }
    @Override public void setClientInfo(java.util.Properties p0) throws java.sql.SQLClientInfoException { delegate.setClientInfo(p0); }
    @Override public java.lang.String getClientInfo(java.lang.String p0) throws java.sql.SQLException { return delegate.getClientInfo(p0); }
    @Override public java.util.Properties getClientInfo() throws java.sql.SQLException { return delegate.getClientInfo(); }
    @Override public java.sql.Array createArrayOf(java.lang.String p0, java.lang.Object[] p1) throws java.sql.SQLException { return delegate.createArrayOf(p0, p1); }
    @Override public java.sql.Struct createStruct(java.lang.String p0, java.lang.Object[] p1) throws java.sql.SQLException { return delegate.createStruct(p0, p1); }
    @Override public void setSchema(java.lang.String p0) throws java.sql.SQLException { delegate.setSchema(p0); }
    @Override public java.lang.String getSchema() throws java.sql.SQLException { return delegate.getSchema(); }
    @Override public void abort(java.util.concurrent.Executor p0) throws java.sql.SQLException {
        lease.observeVoid("LEASE_RELEASE", "abort", 1, null, () -> delegate.abort(p0));
    }
    @Override public void setNetworkTimeout(java.util.concurrent.Executor p0, int p1) throws java.sql.SQLException { delegate.setNetworkTimeout(p0, p1); }
    @Override public int getNetworkTimeout() throws java.sql.SQLException { return delegate.getNetworkTimeout(); }
    @Override public void beginRequest() throws java.sql.SQLException { delegate.beginRequest(); }
    @Override public void endRequest() throws java.sql.SQLException { delegate.endRequest(); }
    @Override public boolean setShardingKeyIfValid(java.sql.ShardingKey p0, java.sql.ShardingKey p1, int p2) throws java.sql.SQLException { return delegate.setShardingKeyIfValid(p0, p1, p2); }
    @Override public boolean setShardingKeyIfValid(java.sql.ShardingKey p0, int p1) throws java.sql.SQLException { return delegate.setShardingKeyIfValid(p0, p1); }
    @Override public void setShardingKey(java.sql.ShardingKey p0, java.sql.ShardingKey p1) throws java.sql.SQLException { delegate.setShardingKey(p0, p1); }
    @Override public void setShardingKey(java.sql.ShardingKey p0) throws java.sql.SQLException { delegate.setShardingKey(p0); }
}
