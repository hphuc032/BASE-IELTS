package com.baseielts.fixture;

import com.baseielts.platform.BaseIeltsApplication;
import com.baseielts.platform.content.CatalogStaffApi;
import com.baseielts.platform.content.publicprojection.LocalTunnelPublicProjection;
import com.baseielts.platform.content.exercise.ExerciseStaffApi;
import com.baseielts.platform.content.publication.PublicationStaffApi;
import com.baseielts.platform.content.reading.ReadingStaffApi;
import com.baseielts.platform.identity.StaffAuthentication;
import com.baseielts.platform.identity.LocalTunnelDemoAccounts;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.context.support.StandardServletEnvironment;

import java.sql.DriverManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Local browser-acceptance entry point. This class is excluded from the application artifact. */
public final class LocalTunnelDemoServer {
    private static final Pattern JDBC = Pattern.compile(
        "jdbc:postgresql://127\\.0\\.0\\.1:([0-9]{1,5})/(m25_public_fresh_[a-f0-9]{32})");
    private static final String RUNTIME = "base_ielts_runtime";
    private static final String READER = "content_staff_reader";
    private static final String WRITER = "content_author_writer";
    private static final String PUBLISHER = "content_publisher_writer";
    private static final String MIGRATOR = "base_ielts_migration";
    private static final List<String> VERSIONS = List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10",
        "11", "12", "13", "14", "15", "16", "17", "17.1", "17.2", "17.3", "20", "21", "22", "23", "24");
    private static final List<Integer> CHECKSUMS = List.of(163797691, -1732981579, 1993754834, -1801631601,
        -1279815290, -886709519, -1783085774, -570006040, -284914247, -450877184, 2147179451, -616686050,
        -1101706893, -542092545, -570604612, 957144442, -1839450935, -849333919, 596848059, -574889560,
        -2093780442, 1011605651, -1743238524, -2017238199, 2117271771);

    private LocalTunnelDemoServer() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 0 || !"true".equals(System.getenv("BASE_G02_DEMO_STAFF_FIXTURE"))) {
            throw new IllegalArgumentException("Explicit G02 local Demo opt-in without application arguments required");
        }
        var target = fixtureTarget(required("JDBC_URL"));
        if ("true".equals(System.getenv("BASE_G02_DEMO_MIGRATE_ONLY"))) {
            migrate(target);
            return;
        }
        if ("true".equals(System.getenv("BASE_G02_DEMO_PROVISION_ONLY"))) {
            String runtime = required("RUNTIME_PASSWORD");
            String operator = required("OPERATOR_PASSWORD");
            attest(target, RUNTIME, runtime, true);
            attest(target, "deployment_operator", operator, true);
            LocalTunnelDemoAccounts.provision(target.url(), operator, runtime, List.of(
                required("STAFF_PASSWORD"), required("STUDENT_ONE_PASSWORD"), required("STUDENT_TWO_PASSWORD")));
            System.out.println("Provisioned one synthetic Staff and two synthetic Students");
            return;
        }
        start(target);
    }

    private static void migrate(Target target) throws SQLException {
        String password = required("MIGRATION_PASSWORD");
        attest(target, MIGRATOR, password, false);
        var flyway = Flyway.configure()
            .dataSource(target.url(), MIGRATOR, password)
            .defaultSchema("identity")
            .initSql("SET ROLE identity_migration_owner")
            .target("24")
            .load();
        int installed = flyway.migrate().migrationsExecuted;
        flyway.validate();
        List<MigrationInfo> applied = Arrays.stream(flyway.info().applied())
            .filter(migration -> migration.getVersion() != null).toList();
        if (!VERSIONS.equals(applied.stream().map(migration -> migration.getVersion().getVersion()).toList())
            || !CHECKSUMS.equals(applied.stream().map(MigrationInfo::getChecksum).toList())
            || !applied.getLast().getScript().equals("V24__public_projection_contract.sql")
            || flyway.migrate().migrationsExecuted != 0) {
            throw new IllegalStateException("G02 local Demo Flyway history or repeat validation differs from the baseline");
        }
        System.out.printf("G02 local Demo PostgreSQL 17.12: applied %d migrations, validated 25 checksums through V24, rerun 0%n",
            installed);
    }

    private static void start(Target target) throws Exception {
        var passwords = Map.of(
            RUNTIME, required("RUNTIME_PASSWORD"),
            READER, required("READER_PASSWORD"),
            WRITER, required("WRITER_PASSWORD"),
            PUBLISHER, required("PUBLISHER_PASSWORD"));
        for (var credential : passwords.entrySet()) {
            attest(target, credential.getKey(), credential.getValue(), true);
        }
        String configuredPort = System.getenv("BASE_G02_DEMO_SERVER_PORT");
        int serverPort = tcpPort(configuredPort == null ? "18090" : configuredPort);
        String publicPassword = required("PUBLIC_PASSWORD");
        attest(target, "content_public_reader", publicPassword, true);
        Path stop = Path.of(required("STOP_FILE")).toAbsolutePath().normalize();
        if (!"backend.stop".equals(stop.getFileName().toString()) || !Files.isDirectory(stop.getParent())
            || Files.exists(stop)) {
            throw new IllegalArgumentException("Expected a new owned backend stop marker");
        }
        var properties = new LinkedHashMap<String, Object>();
        properties.put("spring.config.location", "classpath:/application.yaml,classpath:/application-demo.yml");
        properties.put("spring.profiles.active", "demo");
        properties.put("spring.datasource.url", target.url());
        properties.put("spring.datasource.username", RUNTIME);
        properties.put("spring.datasource.password", passwords.get(RUNTIME));
        properties.put("spring.flyway.enabled", false);
        properties.put("server.address", "127.0.0.1");
        properties.put("server.port", serverPort);
        properties.put("base.identity.enabled", true);
        properties.put("base.gateway.enabled", true);
        properties.put("base.gateway.local-demo", true);
        properties.put("BASE_GATEWAY_AUDIENCE", "https://base-ielts-demo.local");
        properties.put("BASE_GATEWAY_KEY_ID", required("GATEWAY_KEY_ID"));
        properties.put("BASE_GATEWAY_KEY_HEX", required("GATEWAY_KEY_HEX"));
        properties.put("base.catalog.enabled", true);
        properties.put("base.reading.enabled", true);
        properties.put("base.exercise.enabled", true);
        properties.put("base.publication.enabled", true);

        var environment = new StandardServletEnvironment();
        var sources = environment.getPropertySources();
        sources.remove(StandardServletEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardServletEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.addFirst(new MapPropertySource("staffDemoFixture", properties));
        var application = new SpringApplication(BaseIeltsApplication.class);
        application.setEnvironment(environment);
        var pools = new StaffPools(target, passwords);
        application.addInitializers(context -> {
            var web = (GenericWebApplicationContext) context;
            LocalTunnelPublicProjection.register(web, target.url(), publicPassword);
            web.registerBean(StaffPools.class, () -> pools, definition -> definition.setDestroyMethodName("close"));
            web.registerBean(CatalogStaffApi.Databases.class, () -> pools.catalog);
            web.registerBean(ReadingStaffApi.Databases.class, () -> pools.reading);
            web.registerBean(ExerciseStaffApi.Databases.class, () -> pools.exercise);
            web.registerBean(PublicationStaffApi.Databases.class, () -> pools.publication);
        });
        try {
            try (var running = application.run()) {
                while (!Files.exists(stop)) Thread.sleep(100);
            }
        } catch (RuntimeException | Error failure) {
            pools.close();
            throw failure;
        }
    }

    private static void attest(Target target, String role, String password, boolean requireSchema) throws SQLException {
        try (var connection = DriverManager.getConnection(target.url(), role, password);
             var statement = connection.prepareStatement("""
                 select current_database(), current_setting('server_version_num'),
                        session_user, current_user, host(inet_server_addr()), inet_server_port(),
                        pg_catalog.to_regnamespace('public_projection') is not null
                 """);
             var entry = statement.executeQuery()) {
            if (!entry.next() || !target.database().equals(entry.getString(1)) || !"170012".equals(entry.getString(2))
                || !role.equals(entry.getString(3)) || !role.equals(entry.getString(4))
                || !"127.0.0.1".equals(entry.getString(5)) || target.port() != entry.getInt(6)
                || (requireSchema && !entry.getBoolean(7))) {
                throw new IllegalStateException("Unexpected G02 local Demo database, PostgreSQL version, role or schema");
            }
        }
    }

    private static Target fixtureTarget(String value) {
        var matcher = JDBC.matcher(value);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("M2.6 requires a dedicated staff_demo fixture on IPv4 loopback");
        }
        return new Target(value, matcher.group(2), tcpPort(matcher.group(1)));
    }

    private static int tcpPort(String value) {
        if (!value.matches("[1-9][0-9]{0,4}") || Integer.parseInt(value) > 65535) {
            throw new IllegalArgumentException("Invalid fixture TCP port");
        }
        return Integer.parseInt(value);
    }

    private static String required(String name) {
        String value = System.getenv("BASE_G02_DEMO_" + name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing BASE_G02_DEMO_" + name);
        }
        return value;
    }

    private record Target(String url, String database, int port) {}

    private static final class StaffPools implements AutoCloseable {
        private final List<HikariDataSource> dataSources = new ArrayList<>();
        private final CatalogStaffApi.Databases catalog;
        private final ReadingStaffApi.Databases reading;
        private final ExerciseStaffApi.Databases exercise;
        private final PublicationStaffApi.Databases publication;

        StaffPools(Target target, Map<String, String> passwords) {
            try {
                catalog = new CatalogStaffApi.Databases(
                    create(target, passwords, "catalog-read", READER, 3),
                    create(target, passwords, "catalog-write", WRITER, 2));
                var staffRead = new StaffAuthentication.Database(StaffAuthentication.Access.READ,
                    create(target, passwords, "authoring-read", READER, 2));
                var staffWrite = new StaffAuthentication.Database(StaffAuthentication.Access.WRITE,
                    create(target, passwords, "authoring-write", WRITER, 2));
                reading = new ReadingStaffApi.Databases(staffRead, staffWrite);
                exercise = new ExerciseStaffApi.Databases(staffRead, staffWrite);
                var publicationRead = new StaffAuthentication.Database(StaffAuthentication.Access.READ,
                    create(target, passwords, "publication-read", READER, 2));
                var publish = new StaffAuthentication.Database(StaffAuthentication.Access.PUBLISH,
                    create(target, passwords, "publication-write", PUBLISHER, 2));
                publication = new PublicationStaffApi.Databases(publicationRead, publish, 4, 99, 2, 2);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private HikariDataSource create(Target target, Map<String, String> passwords, String name, String role, int size) {
            var config = new HikariConfig();
            config.setPoolName("staff-demo-" + name);
            config.setJdbcUrl(target.url());
            config.setUsername(role);
            config.setPassword(passwords.get(role));
            config.setMinimumIdle(0);
            config.setMaximumPoolSize(size);
            config.setConnectionTimeout(1_000);
            var pool = new HikariDataSource(config);
            dataSources.add(pool);
            return pool;
        }

        @Override
        public void close() {
            dataSources.forEach(HikariDataSource::close);
        }
    }
}
