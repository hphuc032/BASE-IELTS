package com.baseielts.platform.content.publicprojection;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.support.GenericWebApplicationContext;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.baseielts.platform.content.publicprojection.PublicQuery.Read;

/** Reuses the test fixture read contract on the single signed Demo listener. */
public final class LocalTunnelPublicProjection {
    private static final List<Binding> ROUTES = List.of(
            new Binding("/public/courses", Read.COURSES),
            new Binding("/public/courses/([^/]+)/levels", Read.LEVELS),
            new Binding("/public/levels/([^/]+)/lessons", Read.LESSONS),
            new Binding("/public/lessons/([^/]+)", Read.LESSON_READING),
            new Binding("/reading", Read.PASSAGES),
            new Binding("/reading/slug/([^/]+)", Read.PASSAGE_SLUG),
            new Binding("/reading/([^/]+)/exercises", Read.PASSAGE_EXERCISES),
            new Binding("/reading/([^/]+)", Read.PASSAGE_ID),
            new Binding("/exercises", Read.EXERCISES),
            new Binding("/exercises/slug/([^/]+)", Read.EXERCISE_SLUG),
            new Binding("/exercises/([^/]+)", Read.EXERCISE_ID));

    private LocalTunnelPublicProjection() {}

    public static void register(GenericWebApplicationContext application, String jdbcUrl, String password) {
        application.registerBean(LocalTunnelPublicProjection.class.getName() + ".resources", Resources.class,
            () -> new Resources(jdbcUrl, password), definition -> definition.setDestroyMethodName("close"));
        application.registerBean(LocalTunnelPublicProjection.class.getName() + ".filter", FilterRegistrationBean.class,
            () -> filter(application.getBean(Resources.class).projection));
    }

    private static FilterRegistrationBean<Filter> filter(PublicProjection projection) {
        Filter handler = (rawRequest, rawResponse, chain) -> {
            var request = (HttpServletRequest) rawRequest;
            var response = (HttpServletResponse) rawResponse;
            if (!"GET".equals(request.getMethod())
                || ROUTES.stream().noneMatch(binding -> binding.path().matcher(request.getRequestURI()).matches())) {
                chain.doFilter(request, response);
                return;
            }
            var projected = project(request, projection);
            response.setStatus(projected.getStatusCode().value());
            projected.getHeaders().forEach((name, values) -> values.forEach(value -> response.addHeader(name, value)));
            byte[] body = projected.getBody();
            response.setContentLength(body.length);
            response.getOutputStream().write(body);
        };
        var registration = new FilterRegistrationBean<>(handler);
        registration.setName("demoPublicProjection");
        registration.addUrlPatterns("/api/v1/*");
        registration.setDispatcherTypes(DispatcherType.REQUEST);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 21);
        return registration;
    }

    private static final class Resources implements AutoCloseable {
        private final HikariDataSource backing;
        private final PublicReaderPool pool;
        private final PublicProjection projection;

        Resources(String jdbcUrl, String password) {
            var source = new PGSimpleDataSource();
            source.setURL(jdbcUrl);
            source.setUser(PublicReaderPool.LOGIN);
            source.setPassword(password);
            source.setConnectTimeout(3);
            source.setSocketTimeout(3);
            var config = new HikariConfig();
            config.setDataSource(source);
            config.setPoolName("g02-demo-public");
            config.setReadOnly(true);
            config.setMaximumPoolSize(PublicReaderPool.CAPACITY);
            config.setMinimumIdle(PublicReaderPool.CAPACITY);
            config.setConnectionTimeout(2_000);
            backing = new HikariDataSource(config);
            try {
                pool = new PublicReaderPool(backing);
                projection = new PublicProjection(pool);
            } catch (java.sql.SQLException failure) {
                backing.close();
                throw new IllegalStateException("Unable to open the dedicated Demo public reader", failure);
            } catch (RuntimeException | Error failure) {
                backing.close();
                throw failure;
            }
        }

        @Override
        public void close() {
            try {
                pool.close();
            } finally {
                backing.close();
            }
        }
    }

    private static ResponseEntity<byte[]> project(HttpServletRequest request, PublicProjection application) {
        if (!"GET".equals(request.getMethod())) return PublicProjection.error(404);
        for (var binding : ROUTES) {
            var match = binding.path().matcher(request.getRequestURI());
            if (match.matches()) {
                long started = application.clock();
                final Map<String, String[]> parameters;
                try {
                    parameters = PublicReadInput.decodeQuery(request.getQueryString());
                } catch (IllegalArgumentException invalid) {
                    application.recordRequestParse(started);
                    return application.requestParseError();
                }
                application.recordRequestParse(started);
                return application.read(binding.read(), match.groupCount() == 0 ? null : match.group(1), parameters);
            }
        }
        return PublicProjection.error(404);
    }

    private record Binding(Pattern path, Read read) {
        Binding(String path, Read read) {
            this(Pattern.compile("/api/v1" + path), read);
        }
    }
}
