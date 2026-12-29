package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.NormalizedSql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** Concrete zero-reflection delegating PreparedStatement wrapper reusing pre-normalized SQL. */
class LeasedPreparedStatement extends LeasedStatement implements PreparedStatement {
    final PreparedStatement pdelegate;
    final NormalizedSql preparedSql;

    LeasedPreparedStatement(PreparedStatement delegate, JdbcLease lease, Connection appConnection, NormalizedSql preparedSql) {
        super(delegate, lease, appConnection);
        this.pdelegate = delegate;
        this.preparedSql = preparedSql;
    }

    @Override public int[] executeBatch() throws SQLException {
        return lease.observe("JDBC_EXECUTE", "executeBatch", 0, preparedSql, pdelegate::executeBatch);
    }
    @Override public long[] executeLargeBatch() throws SQLException {
        return lease.observe("JDBC_EXECUTE", "executeLargeBatch", 0, preparedSql, pdelegate::executeLargeBatch);
    }
    @Override public java.sql.ResultSet executeQuery() throws java.sql.SQLException {
        return rows(lease.observe("JDBC_EXECUTE", "executeQuery", 0, preparedSql, () -> pdelegate.executeQuery()));
    }
    @Override public int executeUpdate() throws java.sql.SQLException {
        return lease.observe("JDBC_EXECUTE", "executeUpdate", 0, preparedSql, () -> pdelegate.executeUpdate());
    }
    @Override public void setNull(int p0, int p1) throws java.sql.SQLException { pdelegate.setNull(p0, p1); }
    @Override public void setBoolean(int p0, boolean p1) throws java.sql.SQLException { pdelegate.setBoolean(p0, p1); }
    @Override public void setByte(int p0, byte p1) throws java.sql.SQLException { pdelegate.setByte(p0, p1); }
    @Override public void setShort(int p0, short p1) throws java.sql.SQLException { pdelegate.setShort(p0, p1); }
    @Override public void setInt(int p0, int p1) throws java.sql.SQLException { pdelegate.setInt(p0, p1); }
    @Override public void setLong(int p0, long p1) throws java.sql.SQLException { pdelegate.setLong(p0, p1); }
    @Override public void setFloat(int p0, float p1) throws java.sql.SQLException { pdelegate.setFloat(p0, p1); }
    @Override public void setDouble(int p0, double p1) throws java.sql.SQLException { pdelegate.setDouble(p0, p1); }
    @Override public void setBigDecimal(int p0, java.math.BigDecimal p1) throws java.sql.SQLException { pdelegate.setBigDecimal(p0, p1); }
    @Override public void setString(int p0, java.lang.String p1) throws java.sql.SQLException { pdelegate.setString(p0, p1); }
    @Override public void setBytes(int p0, byte[] p1) throws java.sql.SQLException { pdelegate.setBytes(p0, p1); }
    @Override public void setDate(int p0, java.sql.Date p1) throws java.sql.SQLException { pdelegate.setDate(p0, p1); }
    @Override public void setTime(int p0, java.sql.Time p1) throws java.sql.SQLException { pdelegate.setTime(p0, p1); }
    @Override public void setTimestamp(int p0, java.sql.Timestamp p1) throws java.sql.SQLException { pdelegate.setTimestamp(p0, p1); }
    @Override public void setAsciiStream(int p0, java.io.InputStream p1, int p2) throws java.sql.SQLException { pdelegate.setAsciiStream(p0, p1, p2); }
    @Override public void setUnicodeStream(int p0, java.io.InputStream p1, int p2) throws java.sql.SQLException { pdelegate.setUnicodeStream(p0, p1, p2); }
    @Override public void setBinaryStream(int p0, java.io.InputStream p1, int p2) throws java.sql.SQLException { pdelegate.setBinaryStream(p0, p1, p2); }
    @Override public void clearParameters() throws java.sql.SQLException { pdelegate.clearParameters(); }
    @Override public void setObject(int p0, java.lang.Object p1, int p2) throws java.sql.SQLException { pdelegate.setObject(p0, p1, p2); }
    @Override public void setObject(int p0, java.lang.Object p1) throws java.sql.SQLException { pdelegate.setObject(p0, p1); }
    @Override public boolean execute() throws java.sql.SQLException {
        return lease.observe("JDBC_EXECUTE", "execute", 0, preparedSql, () -> pdelegate.execute());
    }
    @Override public void addBatch() throws java.sql.SQLException { pdelegate.addBatch(); }
    @Override public void setCharacterStream(int p0, java.io.Reader p1, int p2) throws java.sql.SQLException { pdelegate.setCharacterStream(p0, p1, p2); }
    @Override public void setRef(int p0, java.sql.Ref p1) throws java.sql.SQLException { pdelegate.setRef(p0, p1); }
    @Override public void setBlob(int p0, java.sql.Blob p1) throws java.sql.SQLException { pdelegate.setBlob(p0, p1); }
    @Override public void setClob(int p0, java.sql.Clob p1) throws java.sql.SQLException { pdelegate.setClob(p0, p1); }
    @Override public void setArray(int p0, java.sql.Array p1) throws java.sql.SQLException { pdelegate.setArray(p0, p1); }
    @Override public java.sql.ResultSetMetaData getMetaData() throws java.sql.SQLException { return pdelegate.getMetaData(); }
    @Override public void setDate(int p0, java.sql.Date p1, java.util.Calendar p2) throws java.sql.SQLException { pdelegate.setDate(p0, p1, p2); }
    @Override public void setTime(int p0, java.sql.Time p1, java.util.Calendar p2) throws java.sql.SQLException { pdelegate.setTime(p0, p1, p2); }
    @Override public void setTimestamp(int p0, java.sql.Timestamp p1, java.util.Calendar p2) throws java.sql.SQLException { pdelegate.setTimestamp(p0, p1, p2); }
    @Override public void setNull(int p0, int p1, java.lang.String p2) throws java.sql.SQLException { pdelegate.setNull(p0, p1, p2); }
    @Override public void setURL(int p0, java.net.URL p1) throws java.sql.SQLException { pdelegate.setURL(p0, p1); }
    @Override public java.sql.ParameterMetaData getParameterMetaData() throws java.sql.SQLException { return pdelegate.getParameterMetaData(); }
    @Override public void setRowId(int p0, java.sql.RowId p1) throws java.sql.SQLException { pdelegate.setRowId(p0, p1); }
    @Override public void setNString(int p0, java.lang.String p1) throws java.sql.SQLException { pdelegate.setNString(p0, p1); }
    @Override public void setNCharacterStream(int p0, java.io.Reader p1, long p2) throws java.sql.SQLException { pdelegate.setNCharacterStream(p0, p1, p2); }
    @Override public void setNClob(int p0, java.sql.NClob p1) throws java.sql.SQLException { pdelegate.setNClob(p0, p1); }
    @Override public void setClob(int p0, java.io.Reader p1, long p2) throws java.sql.SQLException { pdelegate.setClob(p0, p1, p2); }
    @Override public void setBlob(int p0, java.io.InputStream p1, long p2) throws java.sql.SQLException { pdelegate.setBlob(p0, p1, p2); }
    @Override public void setNClob(int p0, java.io.Reader p1, long p2) throws java.sql.SQLException { pdelegate.setNClob(p0, p1, p2); }
    @Override public void setSQLXML(int p0, java.sql.SQLXML p1) throws java.sql.SQLException { pdelegate.setSQLXML(p0, p1); }
    @Override public void setObject(int p0, java.lang.Object p1, int p2, int p3) throws java.sql.SQLException { pdelegate.setObject(p0, p1, p2, p3); }
    @Override public void setAsciiStream(int p0, java.io.InputStream p1, long p2) throws java.sql.SQLException { pdelegate.setAsciiStream(p0, p1, p2); }
    @Override public void setBinaryStream(int p0, java.io.InputStream p1, long p2) throws java.sql.SQLException { pdelegate.setBinaryStream(p0, p1, p2); }
    @Override public void setCharacterStream(int p0, java.io.Reader p1, long p2) throws java.sql.SQLException { pdelegate.setCharacterStream(p0, p1, p2); }
    @Override public void setAsciiStream(int p0, java.io.InputStream p1) throws java.sql.SQLException { pdelegate.setAsciiStream(p0, p1); }
    @Override public void setBinaryStream(int p0, java.io.InputStream p1) throws java.sql.SQLException { pdelegate.setBinaryStream(p0, p1); }
    @Override public void setCharacterStream(int p0, java.io.Reader p1) throws java.sql.SQLException { pdelegate.setCharacterStream(p0, p1); }
    @Override public void setNCharacterStream(int p0, java.io.Reader p1) throws java.sql.SQLException { pdelegate.setNCharacterStream(p0, p1); }
    @Override public void setClob(int p0, java.io.Reader p1) throws java.sql.SQLException { pdelegate.setClob(p0, p1); }
    @Override public void setBlob(int p0, java.io.InputStream p1) throws java.sql.SQLException { pdelegate.setBlob(p0, p1); }
    @Override public void setNClob(int p0, java.io.Reader p1) throws java.sql.SQLException { pdelegate.setNClob(p0, p1); }
    @Override public void setObject(int p0, java.lang.Object p1, java.sql.SQLType p2, int p3) throws java.sql.SQLException { pdelegate.setObject(p0, p1, p2, p3); }
    @Override public void setObject(int p0, java.lang.Object p1, java.sql.SQLType p2) throws java.sql.SQLException { pdelegate.setObject(p0, p1, p2); }
    @Override public long executeLargeUpdate() throws java.sql.SQLException {
        return lease.observe("JDBC_EXECUTE", "executeLargeUpdate", 0, preparedSql, () -> pdelegate.executeLargeUpdate());
    }
}
