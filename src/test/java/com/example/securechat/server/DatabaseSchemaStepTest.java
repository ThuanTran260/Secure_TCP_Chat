package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLSyntaxErrorException;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What the operator is told when the schema step fails; needs no database. */
class DatabaseSchemaStepTest {

    @Test
    void failureThatIsNoMismatchIsReportedAsAConnectionProblem() {
        for (SQLException failure : List.of(
                new SQLNonTransientConnectionException("Communications link failure", "08S01", 0),
                new SQLSyntaxErrorException("CREATE command denied to user", "42000", 1142))) {
            IOException refused = assertThrows(IOException.class, () -> Database.ensureSchema(failing(failure)));

            assertEquals("Không thể kết nối MySQL: " + failure.getClass().getSimpleName() + ": "
                    + failure.getMessage(), refused.getMessage());
        }
    }

    @Test
    void failureCausedByTheTablesIsReportedAsAMismatch() {
        SQLException failure = new SQLSyntaxErrorException("Unknown column 'name' in 'field list'", "42S22", 1054);

        IOException refused = assertThrows(IOException.class, () -> Database.ensureSchema(failing(failure)));

        assertEquals("Cấu trúc cơ sở dữ liệu không khớp: SQLSyntaxErrorException: "
                + "Unknown column 'name' in 'field list'", refused.getMessage());
    }

    /** A connection on which no statement can be run. */
    private static Connection failing(SQLException failure) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, arguments) -> {
                    throw failure;
                });
    }
}
