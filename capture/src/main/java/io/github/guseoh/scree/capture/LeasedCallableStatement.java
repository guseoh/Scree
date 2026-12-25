package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.NormalizedSql;

import java.sql.CallableStatement;
import java.sql.Connection;

/** Concrete zero-reflection delegating CallableStatement wrapper. */
final class LeasedCallableStatement extends LeasedPreparedStatement implements CallableStatement {
    private final CallableStatement cdelegate;

    LeasedCallableStatement(CallableStatement delegate, JdbcLease lease, Connection appConnection, NormalizedSql preparedSql) {
        super(delegate, lease, appConnection, preparedSql);
        this.cdelegate = delegate;
    }
    @Override public void registerOutParameter(int p0, int p1) throws java.sql.SQLException { cdelegate.registerOutParameter(p0, p1); }
    @Override public void registerOutParameter(int p0, int p1, int p2) throws java.sql.SQLException { cdelegate.registerOutParameter(p0, p1, p2); }
    @Override public boolean wasNull() throws java.sql.SQLException { return cdelegate.wasNull(); }
    @Override public java.lang.String getString(int p0) throws java.sql.SQLException { return cdelegate.getString(p0); }
    @Override public boolean getBoolean(int p0) throws java.sql.SQLException { return cdelegate.getBoolean(p0); }
    @Override public byte getByte(int p0) throws java.sql.SQLException { return cdelegate.getByte(p0); }
    @Override public short getShort(int p0) throws java.sql.SQLException { return cdelegate.getShort(p0); }
    @Override public int getInt(int p0) throws java.sql.SQLException { return cdelegate.getInt(p0); }
    @Override public long getLong(int p0) throws java.sql.SQLException { return cdelegate.getLong(p0); }
    @Override public float getFloat(int p0) throws java.sql.SQLException { return cdelegate.getFloat(p0); }
    @Override public double getDouble(int p0) throws java.sql.SQLException { return cdelegate.getDouble(p0); }
    @Override public java.math.BigDecimal getBigDecimal(int p0, int p1) throws java.sql.SQLException { return cdelegate.getBigDecimal(p0, p1); }
    @Override public byte[] getBytes(int p0) throws java.sql.SQLException { return cdelegate.getBytes(p0); }
    @Override public java.sql.Date getDate(int p0) throws java.sql.SQLException { return cdelegate.getDate(p0); }
    @Override public java.sql.Time getTime(int p0) throws java.sql.SQLException { return cdelegate.getTime(p0); }
    @Override public java.sql.Timestamp getTimestamp(int p0) throws java.sql.SQLException { return cdelegate.getTimestamp(p0); }
    @Override public java.lang.Object getObject(int p0) throws java.sql.SQLException { return cdelegate.getObject(p0); }
    @Override public java.math.BigDecimal getBigDecimal(int p0) throws java.sql.SQLException { return cdelegate.getBigDecimal(p0); }
    @Override public java.lang.Object getObject(int p0, java.util.Map<java.lang.String, java.lang.Class<?>> p1) throws java.sql.SQLException { return cdelegate.getObject(p0, p1); }
    @Override public java.sql.Ref getRef(int p0) throws java.sql.SQLException { return cdelegate.getRef(p0); }
    @Override public java.sql.Blob getBlob(int p0) throws java.sql.SQLException { return cdelegate.getBlob(p0); }
    @Override public java.sql.Clob getClob(int p0) throws java.sql.SQLException { return cdelegate.getClob(p0); }
    @Override public java.sql.Array getArray(int p0) throws java.sql.SQLException { return cdelegate.getArray(p0); }
    @Override public java.sql.Date getDate(int p0, java.util.Calendar p1) throws java.sql.SQLException { return cdelegate.getDate(p0, p1); }
    @Override public java.sql.Time getTime(int p0, java.util.Calendar p1) throws java.sql.SQLException { return cdelegate.getTime(p0, p1); }
    @Override public java.sql.Timestamp getTimestamp(int p0, java.util.Calendar p1) throws java.sql.SQLException { return cdelegate.getTimestamp(p0, p1); }
    @Override public void registerOutParameter(int p0, int p1, java.lang.String p2) throws java.sql.SQLException { cdelegate.registerOutParameter(p0, p1, p2); }
    @Override public void registerOutParameter(java.lang.String p0, int p1) throws java.sql.SQLException { cdelegate.registerOutParameter(p0, p1); }
    @Override public void registerOutParameter(java.lang.String p0, int p1, int p2) throws java.sql.SQLException { cdelegate.registerOutParameter(p0, p1, p2); }
    @Override public void registerOutParameter(java.lang.String p0, int p1, java.lang.String p2) throws java.sql.SQLException { cdelegate.registerOutParameter(p0, p1, p2); }
    @Override public java.net.URL getURL(int p0) throws java.sql.SQLException { return cdelegate.getURL(p0); }
    @Override public void setURL(java.lang.String p0, java.net.URL p1) throws java.sql.SQLException { cdelegate.setURL(p0, p1); }
    @Override public void setNull(java.lang.String p0, int p1) throws java.sql.SQLException { cdelegate.setNull(p0, p1); }
    @Override public void setBoolean(java.lang.String p0, boolean p1) throws java.sql.SQLException { cdelegate.setBoolean(p0, p1); }
    @Override public void setByte(java.lang.String p0, byte p1) throws java.sql.SQLException { cdelegate.setByte(p0, p1); }
    @Override public void setShort(java.lang.String p0, short p1) throws java.sql.SQLException { cdelegate.setShort(p0, p1); }
    @Override public void setInt(java.lang.String p0, int p1) throws java.sql.SQLException { cdelegate.setInt(p0, p1); }
    @Override public void setLong(java.lang.String p0, long p1) throws java.sql.SQLException { cdelegate.setLong(p0, p1); }
    @Override public void setFloat(java.lang.String p0, float p1) throws java.sql.SQLException { cdelegate.setFloat(p0, p1); }
    @Override public void setDouble(java.lang.String p0, double p1) throws java.sql.SQLException { cdelegate.setDouble(p0, p1); }
    @Override public void setBigDecimal(java.lang.String p0, java.math.BigDecimal p1) throws java.sql.SQLException { cdelegate.setBigDecimal(p0, p1); }
    @Override public void setString(java.lang.String p0, java.lang.String p1) throws java.sql.SQLException { cdelegate.setString(p0, p1); }
    @Override public void setBytes(java.lang.String p0, byte[] p1) throws java.sql.SQLException { cdelegate.setBytes(p0, p1); }
    @Override public void setDate(java.lang.String p0, java.sql.Date p1) throws java.sql.SQLException { cdelegate.setDate(p0, p1); }
    @Override public void setTime(java.lang.String p0, java.sql.Time p1) throws java.sql.SQLException { cdelegate.setTime(p0, p1); }
    @Override public void setTimestamp(java.lang.String p0, java.sql.Timestamp p1) throws java.sql.SQLException { cdelegate.setTimestamp(p0, p1); }
    @Override public void setAsciiStream(java.lang.String p0, java.io.InputStream p1, int p2) throws java.sql.SQLException { cdelegate.setAsciiStream(p0, p1, p2); }
    @Override public void setBinaryStream(java.lang.String p0, java.io.InputStream p1, int p2) throws java.sql.SQLException { cdelegate.setBinaryStream(p0, p1, p2); }
    @Override public void setObject(java.lang.String p0, java.lang.Object p1, int p2, int p3) throws java.sql.SQLException { cdelegate.setObject(p0, p1, p2, p3); }
    @Override public void setObject(java.lang.String p0, java.lang.Object p1, int p2) throws java.sql.SQLException { cdelegate.setObject(p0, p1, p2); }
    @Override public void setObject(java.lang.String p0, java.lang.Object p1) throws java.sql.SQLException { cdelegate.setObject(p0, p1); }
    @Override public void setCharacterStream(java.lang.String p0, java.io.Reader p1, int p2) throws java.sql.SQLException { cdelegate.setCharacterStream(p0, p1, p2); }
    @Override public void setDate(java.lang.String p0, java.sql.Date p1, java.util.Calendar p2) throws java.sql.SQLException { cdelegate.setDate(p0, p1, p2); }
    @Override public void setTime(java.lang.String p0, java.sql.Time p1, java.util.Calendar p2) throws java.sql.SQLException { cdelegate.setTime(p0, p1, p2); }
    @Override public void setTimestamp(java.lang.String p0, java.sql.Timestamp p1, java.util.Calendar p2) throws java.sql.SQLException { cdelegate.setTimestamp(p0, p1, p2); }
    @Override public void setNull(java.lang.String p0, int p1, java.lang.String p2) throws java.sql.SQLException { cdelegate.setNull(p0, p1, p2); }
    @Override public java.lang.String getString(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getString(p0); }
    @Override public boolean getBoolean(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getBoolean(p0); }
    @Override public byte getByte(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getByte(p0); }
    @Override public short getShort(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getShort(p0); }
    @Override public int getInt(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getInt(p0); }
    @Override public long getLong(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getLong(p0); }
    @Override public float getFloat(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getFloat(p0); }
    @Override public double getDouble(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getDouble(p0); }
    @Override public byte[] getBytes(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getBytes(p0); }
    @Override public java.sql.Date getDate(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getDate(p0); }
    @Override public java.sql.Time getTime(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getTime(p0); }
    @Override public java.sql.Timestamp getTimestamp(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getTimestamp(p0); }
    @Override public java.lang.Object getObject(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getObject(p0); }
    @Override public java.math.BigDecimal getBigDecimal(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getBigDecimal(p0); }
    @Override public java.lang.Object getObject(java.lang.String p0, java.util.Map<java.lang.String, java.lang.Class<?>> p1) throws java.sql.SQLException { return cdelegate.getObject(p0, p1); }
    @Override public java.sql.Ref getRef(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getRef(p0); }
    @Override public java.sql.Blob getBlob(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getBlob(p0); }
    @Override public java.sql.Clob getClob(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getClob(p0); }
    @Override public java.sql.Array getArray(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getArray(p0); }
    @Override public java.sql.Date getDate(java.lang.String p0, java.util.Calendar p1) throws java.sql.SQLException { return cdelegate.getDate(p0, p1); }
    @Override public java.sql.Time getTime(java.lang.String p0, java.util.Calendar p1) throws java.sql.SQLException { return cdelegate.getTime(p0, p1); }
    @Override public java.sql.Timestamp getTimestamp(java.lang.String p0, java.util.Calendar p1) throws java.sql.SQLException { return cdelegate.getTimestamp(p0, p1); }
    @Override public java.net.URL getURL(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getURL(p0); }
    @Override public java.sql.RowId getRowId(int p0) throws java.sql.SQLException { return cdelegate.getRowId(p0); }
    @Override public java.sql.RowId getRowId(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getRowId(p0); }
    @Override public void setRowId(java.lang.String p0, java.sql.RowId p1) throws java.sql.SQLException { cdelegate.setRowId(p0, p1); }
    @Override public void setNString(java.lang.String p0, java.lang.String p1) throws java.sql.SQLException { cdelegate.setNString(p0, p1); }
    @Override public void setNCharacterStream(java.lang.String p0, java.io.Reader p1, long p2) throws java.sql.SQLException { cdelegate.setNCharacterStream(p0, p1, p2); }
    @Override public void setNClob(java.lang.String p0, java.sql.NClob p1) throws java.sql.SQLException { cdelegate.setNClob(p0, p1); }
    @Override public void setClob(java.lang.String p0, java.io.Reader p1, long p2) throws java.sql.SQLException { cdelegate.setClob(p0, p1, p2); }
    @Override public void setBlob(java.lang.String p0, java.io.InputStream p1, long p2) throws java.sql.SQLException { cdelegate.setBlob(p0, p1, p2); }
    @Override public void setNClob(java.lang.String p0, java.io.Reader p1, long p2) throws java.sql.SQLException { cdelegate.setNClob(p0, p1, p2); }
    @Override public java.sql.NClob getNClob(int p0) throws java.sql.SQLException { return cdelegate.getNClob(p0); }
    @Override public java.sql.NClob getNClob(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getNClob(p0); }
    @Override public void setSQLXML(java.lang.String p0, java.sql.SQLXML p1) throws java.sql.SQLException { cdelegate.setSQLXML(p0, p1); }
    @Override public java.sql.SQLXML getSQLXML(int p0) throws java.sql.SQLException { return cdelegate.getSQLXML(p0); }
    @Override public java.sql.SQLXML getSQLXML(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getSQLXML(p0); }
    @Override public java.lang.String getNString(int p0) throws java.sql.SQLException { return cdelegate.getNString(p0); }
    @Override public java.lang.String getNString(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getNString(p0); }
    @Override public java.io.Reader getNCharacterStream(int p0) throws java.sql.SQLException { return cdelegate.getNCharacterStream(p0); }
    @Override public java.io.Reader getNCharacterStream(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getNCharacterStream(p0); }
    @Override public java.io.Reader getCharacterStream(int p0) throws java.sql.SQLException { return cdelegate.getCharacterStream(p0); }
    @Override public java.io.Reader getCharacterStream(java.lang.String p0) throws java.sql.SQLException { return cdelegate.getCharacterStream(p0); }
    @Override public void setBlob(java.lang.String p0, java.sql.Blob p1) throws java.sql.SQLException { cdelegate.setBlob(p0, p1); }
    @Override public void setClob(java.lang.String p0, java.sql.Clob p1) throws java.sql.SQLException { cdelegate.setClob(p0, p1); }
    @Override public void setAsciiStream(java.lang.String p0, java.io.InputStream p1, long p2) throws java.sql.SQLException { cdelegate.setAsciiStream(p0, p1, p2); }
    @Override public void setBinaryStream(java.lang.String p0, java.io.InputStream p1, long p2) throws java.sql.SQLException { cdelegate.setBinaryStream(p0, p1, p2); }
    @Override public void setCharacterStream(java.lang.String p0, java.io.Reader p1, long p2) throws java.sql.SQLException { cdelegate.setCharacterStream(p0, p1, p2); }
    @Override public void setAsciiStream(java.lang.String p0, java.io.InputStream p1) throws java.sql.SQLException { cdelegate.setAsciiStream(p0, p1); }
    @Override public void setBinaryStream(java.lang.String p0, java.io.InputStream p1) throws java.sql.SQLException { cdelegate.setBinaryStream(p0, p1); }
    @Override public void setCharacterStream(java.lang.String p0, java.io.Reader p1) throws java.sql.SQLException { cdelegate.setCharacterStream(p0, p1); }
    @Override public void setNCharacterStream(java.lang.String p0, java.io.Reader p1) throws java.sql.SQLException { cdelegate.setNCharacterStream(p0, p1); }
    @Override public void setClob(java.lang.String p0, java.io.Reader p1) throws java.sql.SQLException { cdelegate.setClob(p0, p1); }
    @Override public void setBlob(java.lang.String p0, java.io.InputStream p1) throws java.sql.SQLException { cdelegate.setBlob(p0, p1); }
    @Override public void setNClob(java.lang.String p0, java.io.Reader p1) throws java.sql.SQLException { cdelegate.setNClob(p0, p1); }
    @Override public <T> T getObject(int p0, java.lang.Class<T> p1) throws java.sql.SQLException { return cdelegate.getObject(p0, p1); }
    @Override public <T> T getObject(java.lang.String p0, java.lang.Class<T> p1) throws java.sql.SQLException { return cdelegate.getObject(p0, p1); }
    @Override public void setObject(java.lang.String p0, java.lang.Object p1, java.sql.SQLType p2, int p3) throws java.sql.SQLException { cdelegate.setObject(p0, p1, p2, p3); }
    @Override public void setObject(java.lang.String p0, java.lang.Object p1, java.sql.SQLType p2) throws java.sql.SQLException { cdelegate.setObject(p0, p1, p2); }
    @Override public void registerOutParameter(int p0, java.sql.SQLType p1) throws java.sql.SQLException { cdelegate.registerOutParameter(p0, p1); }
    @Override public void registerOutParameter(int p0, java.sql.SQLType p1, int p2) throws java.sql.SQLException { cdelegate.registerOutParameter(p0, p1, p2); }
    @Override public void registerOutParameter(int p0, java.sql.SQLType p1, java.lang.String p2) throws java.sql.SQLException { cdelegate.registerOutParameter(p0, p1, p2); }
    @Override public void registerOutParameter(java.lang.String p0, java.sql.SQLType p1) throws java.sql.SQLException { cdelegate.registerOutParameter(p0, p1); }
    @Override public void registerOutParameter(java.lang.String p0, java.sql.SQLType p1, int p2) throws java.sql.SQLException { cdelegate.registerOutParameter(p0, p1, p2); }
    @Override public void registerOutParameter(java.lang.String p0, java.sql.SQLType p1, java.lang.String p2) throws java.sql.SQLException { cdelegate.registerOutParameter(p0, p1, p2); }
}
