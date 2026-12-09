package com.example.securechat.server;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import java.util.Set;

/**
 * One MySQL database owned by one server: a small connection pool, plus a named lock held for the
 * lifetime of this object so that no second server can work on the same rows.
 */
public final class Database implements AutoCloseable {
    private static final String CONNECT_FAILED = "Không thể kết nối MySQL: ";
    private static final String BUSY = "Đã có một server khác đang dùng cơ sở dữ liệu này";
    private static final String LOCK_NAME = "CONCAT(DATABASE(), '.securechat-server')";
    /**
     * MySQL errors that an existing table of the wrong shape causes while the schema is set up: unknown
     * column (1054, 1072) and a foreign key that cannot be built on it (1215, 1822, 1824, 3734, 3780).
     */
    private static final Set<Integer> SCHEMA_ERRORS = Set.of(1054, 1072, 1215, 1822, 1824, 3734, 3780);

    /** Work done on one connection. */
    @FunctionalInterface
    public interface SqlWork<T> {
        T run(Connection c) throws SQLException;
    }

    private final HikariDataSource pool;
    private final Connection lock;
    private boolean storageOpen;
    private boolean closed;

    private Database(HikariDataSource pool, Connection lock) {
        this.pool = pool;
        this.lock = lock;
    }

    /**
     * Connects, takes the single-server lock and checks the schema.
     *
     * @throws IOException with a message for the operator; it never holds the password
     */
    public static Database open(String url, String user, char[] password) throws IOException {
        HikariDataSource pool = openPool(url, user, password);
        Connection lock = null;
        boolean opened = false;
        try {
            lock = takeLock(url, user, password);
            try (Connection c = pool.getConnection()) {
                ensureSchema(c);
            } catch (SQLException e) {
                throw new IOException(CONNECT_FAILED + describe(e), e);
            }
            opened = true;
            return new Database(pool, lock);
        } finally {
            if (!opened) {
                // Closing the connection also releases the lock if it was taken.
                closeQuietly(lock);
                pool.close();
            }
        }
    }

    /** Creates and checks the tables; only a failure the tables themselves cause is called a mismatch. */
    static void ensureSchema(Connection c) throws IOException {
        try {
            Schema.ensure(c);
        } catch (SQLException e) {
            String prefix = SCHEMA_ERRORS.contains(e.getErrorCode()) ? Schema.MISMATCH : CONNECT_FAILED;
            throw new IOException(prefix + describe(e), e);
        }
    }

    /** Runs {@code work} in one transaction: all of its changes are committed, or none. */
    public <T> T inTransaction(SqlWork<T> work) throws IOException {
        try (Connection c = pool.getConnection()) {
            c.setAutoCommit(false);
            boolean committed = false;
            try {
                T result = work.run(c);
                c.commit();
                committed = true;
                return result;
            } finally {
                if (!committed) rollbackQuietly(c);
            }
        } catch (SQLException e) {
            throw new IOException(describe(e), e);
        }
    }

    /** Runs {@code work} on an autocommit connection. */
    public <T> T query(SqlWork<T> work) throws IOException {
        try (Connection c = pool.getConnection()) {
            return work.run(c);
        } catch (SQLException e) {
            throw new IOException(describe(e), e);
        }
    }

    /** Claims this database for a {@code Storage}; two would keep caches that drift apart. */
    synchronized void acquireStorage() {
        if (storageOpen) throw new IllegalStateException("Storage already open on this database");
        storageOpen = true;
    }

    synchronized void releaseStorage() {
        storageOpen = false;
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        // Release explicitly: after a bare close the server may free the lock a moment later.
        try (Statement statement = lock.createStatement()) {
            statement.execute("SELECT RELEASE_LOCK(" + LOCK_NAME + ")");
        } catch (SQLException e) {
            ChatServer.LOG.fine(() -> "Releasing the database lock failed: " + describe(e));
        }
        closeQuietly(lock);
        pool.close();
    }

    private static HikariDataSource openPool(String url, String user, char[] password) throws IOException {
        try {
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl(url);
            config.setUsername(user);
            config.setPassword(new String(password));
            config.setPoolName("securechat");
            config.setMaximumPoolSize(5);
            config.setConnectionTimeout(5000);
            config.setInitializationFailTimeout(1);
            driverSettings().forEach((name, value) -> config.addDataSourceProperty((String) name, value));
            return new HikariDataSource(config);
        } catch (RuntimeException e) {
            // Hikari wraps the driver's exception; that one says what actually went wrong.
            Throwable reason = e.getCause() instanceof SQLException ? e.getCause() : e;
            throw new IOException(CONNECT_FAILED + describe(reason), e);
        }
    }

    /** Opens the dedicated connection, outside the pool, that owns the single-server lock. */
    private static Connection takeLock(String url, String user, char[] password) throws IOException {
        Properties properties = driverSettings();
        properties.setProperty("user", user);
        properties.setProperty("password", new String(password));
        Connection c = null;
        boolean locked = false;
        try {
            c = DriverManager.getConnection(url, properties);
            try (Statement statement = c.createStatement()) {
                // This connection stays idle, and MySQL drops idle ones after wait_timeout
                // (8 hours by default), which would free the lock under a running server.
                // 2147483 seconds is the largest value MySQL on Windows accepts.
                statement.execute("SET SESSION wait_timeout = 2147483");
                try (ResultSet row = statement.executeQuery("SELECT GET_LOCK(" + LOCK_NAME + ", 0)")) {
                    if (!row.next() || row.getInt(1) != 1) throw new IOException(BUSY);
                }
            }
            locked = true;
            return c;
        } catch (SQLException e) {
            throw new IOException(CONNECT_FAILED + describe(e), e);
        } finally {
            if (!locked) closeQuietly(c);
        }
    }

    private static Properties driverSettings() {
        Properties settings = new Properties();
        settings.setProperty("characterEncoding", "UTF-8");
        settings.setProperty("connectionCollation", "utf8mb4_bin");
        settings.setProperty("connectTimeout", "5000");
        settings.setProperty("socketTimeout", "15000");
        settings.setProperty("rewriteBatchedStatements", "true");
        return settings;
    }

    private static String describe(Throwable e) {
        return e.getClass().getSimpleName() + ": " + e.getMessage();
    }

    private static void rollbackQuietly(Connection c) {
        try {
            c.rollback();
        } catch (SQLException e) {
            ChatServer.LOG.fine(() -> "Rollback failed: " + describe(e));
        }
    }

    private static void closeQuietly(Connection c) {
        if (c == null) return;
        try {
            c.close();
        } catch (SQLException e) {
            ChatServer.LOG.fine(() -> "Closing a database connection failed: " + describe(e));
        }
    }
}
