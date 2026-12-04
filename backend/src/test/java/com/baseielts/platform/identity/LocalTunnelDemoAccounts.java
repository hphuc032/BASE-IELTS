package com.baseielts.platform.identity;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** Offline-only Demo provisioning against existing authorized identity routines. */
public final class LocalTunnelDemoAccounts {
    private LocalTunnelDemoAccounts() {}

    public static void provision(String jdbcUrl, String operatorPassword, String runtimePassword, List<String> passwords)
            throws SQLException {
        var policy = new IdentityPasswords();
        try (var connection = DriverManager.getConnection(jdbcUrl, "deployment_operator", operatorPassword);
             var bootstrap = connection.prepareStatement("select deployment_operator.bootstrap(?, ?, ?)")) {
            bootstrap.setString(1, "staff@local-demo.invalid");
            bootstrap.setString(2, policy.encode(passwords.getFirst()));
            bootstrap.setString(3, "g02-local-synthetic-demo");
            try (var row = bootstrap.executeQuery()) {
                if (!row.next() || row.getObject(1, UUID.class) == null) {
                    throw new IllegalStateException("Demo Staff bootstrap did not create an operator-attested account");
                }
            }
        }

        try (var connection = DriverManager.getConnection(jdbcUrl, "base_ielts_runtime", runtimePassword)) {
            connection.setAutoCommit(false);
            try {
                registerVerified(connection, "student-one@local-demo.invalid", "Demo Student One", policy.encode(passwords.get(1)));
                registerVerified(connection, "student-two@local-demo.invalid", "Demo Student Two", policy.encode(passwords.get(2)));
                connection.commit();
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            }
        }
    }

    private static void registerVerified(Connection connection, String email, String displayName, String hash)
            throws SQLException {
        byte[] digest = OpaqueTokens.digest(OpaqueTokens.create(32));
        try (var register = connection.prepareStatement("select identity_api.register(?, ?)");
             var issue = connection.prepareStatement("select identity_api.issue(?, ?, null, null)");
             var consume = connection.prepareStatement("select identity_api.consume(?, ?)")) {
            register.setString(1, email);
            register.setString(2, displayName);
            try (var row = register.executeQuery()) {
                if (!row.next() || row.getObject(1, UUID.class) == null) {
                    throw new IllegalStateException("Synthetic Student registration already exists");
                }
            }
            issue.setString(1, email);
            issue.setBytes(2, digest);
            requireSuccess(issue);
            consume.setBytes(1, digest);
            consume.setString(2, hash);
            requireSuccess(consume);
        }
    }

    private static void requireSuccess(java.sql.PreparedStatement statement) throws SQLException {
        try (var row = statement.executeQuery()) {
            if (!row.next() || !row.getBoolean(1)) {
                throw new IllegalStateException("Synthetic Student token operation failed");
            }
        }
    }
}
