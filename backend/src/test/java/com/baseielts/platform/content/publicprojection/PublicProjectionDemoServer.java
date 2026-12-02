package com.baseielts.platform.content.publicprojection;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.postgresql.ds.PGSimpleDataSource;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.regex.Pattern;

/** Starts the existing loopback fixture adapter without loading the production Spring application. */
public final class PublicProjectionDemoServer {
    private static final Pattern JDBC = Pattern.compile(
        "jdbc:postgresql://127\\.0\\.0\\.1:([1-9][0-9]{3,4})/(m25_public_(?:fresh|upgrade)_[a-f0-9]{32})");

    private PublicProjectionDemoServer() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 0 || !"true".equals(System.getenv("BASE_M27_PUBLIC_FIXTURE"))) {
            throw new IllegalArgumentException("Explicit M2.7 public fixture opt-in without application arguments required");
        }
        String url = required("JDBC_URL");
        var target = JDBC.matcher(url);
        if (!target.matches()) {
            throw new IllegalArgumentException("M2.7 requires a dedicated m25_public fixture on IPv4 loopback");
        }
        int databasePort = Integer.parseInt(target.group(1));
        if (databasePort < 1024 || databasePort > 65535) {
            throw new IllegalArgumentException("Invalid fixture database port");
        }
        String serverAddress = "127.0.0.1";
        int serverPort = databasePort;
        String dockerAddress = System.getenv("BASE_M27_PUBLIC_DOCKER_ADDRESS");
        if (dockerAddress != null) {
            if (!dockerAddress.matches("[0-9]{1,3}(?:\\.[0-9]{1,3}){3}")
                || !InetAddress.getByName(dockerAddress).isSiteLocalAddress()) {
                throw new IllegalArgumentException("M2.7 requires an attested private Docker server address");
            }
            serverAddress = dockerAddress;
            serverPort = 5432;
        }
        Path stop = Path.of(required("STOP_FILE")).toAbsolutePath().normalize();
        if (!"stop".equals(stop.getFileName().toString()) || !Files.isDirectory(stop.getParent())) {
            throw new IllegalArgumentException("M2.7 requires an owned stop marker named stop");
        }
        if (Files.exists(stop)) return;

        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(PublicReaderPool.LOGIN);
        source.setPassword(required("PASSWORD"));
        source.setConnectTimeout(3);
        source.setSocketTimeout(3);
        attest(source, target.group(2), serverAddress, serverPort);

        var config = new HikariConfig();
        config.setDataSource(source);
        config.setPoolName("m27-public-fixture");
        config.setReadOnly(true);
        config.setMaximumPoolSize(PublicReaderPool.CAPACITY);
        config.setMinimumIdle(PublicReaderPool.CAPACITY);
        config.setConnectionTimeout(2_000);

        Path tomcat = Files.createDirectory(stop.resolveSibling("tomcat"));
        try (var backing = new HikariDataSource(config);
             var pool = new PublicReaderPool(backing);
             var fixture = new PublicProjectionFixtureHttp(tomcat, new PublicProjection(pool))) {
            int port = fixture.uri("/reading").getPort();
            System.out.println("M2.7 PUBLIC FIXTURE READY http://127.0.0.1:" + port);
            System.out.flush();
            while (!Files.exists(stop)) Thread.sleep(100);
        }
    }

    private static void attest(PGSimpleDataSource source, String database, String address, int port) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.setQueryTimeout(2);
            try (var rows = statement.executeQuery("""
                select current_database(), current_setting('server_version_num'),
                       host(inet_server_addr()), inet_server_port(), session_user, current_user,
                       has_schema_privilege(session_user, 'public_projection', 'USAGE')
                """)) {
                if (!rows.next() || !database.equals(rows.getString(1)) || !"170012".equals(rows.getString(2))
                    || !address.equals(rows.getString(3)) || rows.getInt(4) != port
                    || !PublicReaderPool.LOGIN.equals(rows.getString(5))
                    || !PublicReaderPool.LOGIN.equals(rows.getString(6)) || !rows.getBoolean(7)) {
                    throw new IllegalStateException("Unexpected M2.7 fixture PostgreSQL server, database or reader role");
                }
            }
        }
    }

    private static String required(String name) {
        String value = System.getenv("BASE_M27_PUBLIC_" + name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing BASE_M27_PUBLIC_" + name);
        return value;
    }
}
