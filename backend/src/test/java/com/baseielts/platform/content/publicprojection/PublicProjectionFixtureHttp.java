package com.baseielts.platform.content.publicprojection;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.startup.Tomcat;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Pattern;

import static com.baseielts.platform.content.publicprojection.PublicQuery.Read;

final class PublicProjectionFixtureHttp implements AutoCloseable {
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

    private final Tomcat tomcat = new Tomcat();
    private final LongAdder writeNanos = new LongAdder();
    private final LongAdder writeFailures = new LongAdder();
    private final LongAdder writes = new LongAdder();

    PublicProjectionFixtureHttp(Path base, PublicProjection application) throws Exception {
        this(base, application, false);
    }

    PublicProjectionFixtureHttp(Path base, PublicProjection application, boolean diagnostic) throws Exception {
        tomcat.setBaseDir(base.toString());
        tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        var context = tomcat.addContext("", base.toString());
        Tomcat.addServlet(context, "m25-test-only", new HttpServlet() {
            @Override
            protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
                ResponseEntity<byte[]> projected = project(request, application);
                response.setStatus(projected.getStatusCode().value());
                projected.getHeaders().forEach((name, values) ->
                        values.forEach(value -> response.addHeader(name, value)));
                byte[] body = projected.getBody();
                response.setContentLength(body.length);
                long started = diagnostic ? System.nanoTime() : 0;
                try {
                    response.getOutputStream().write(body);
                } catch (IOException failure) {
                    if (diagnostic) writeFailures.increment();
                    throw failure;
                } finally {
                    if (diagnostic) {
                        writeNanos.add(System.nanoTime() - started);
                        writes.increment();
                    }
                }
            }
        });
        context.addServletMappingDecoded("/*", "m25-test-only");
        tomcat.start();
    }

    WireMetrics wireMetrics() {
        return new WireMetrics(writes.sum(), writeFailures.sum(), writeNanos.sum());
    }

    record WireMetrics(long writes, long failures, long nanos) {}

    URI uri(String path) {
        return URI.create("http://127.0.0.1:" + tomcat.getConnector().getLocalPort() + "/api/v1" + path);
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

    @Override
    public void close() throws Exception {
        try {
            tomcat.stop();
        } finally {
            tomcat.destroy();
        }
    }

    private record Binding(Pattern path, Read read) {
        Binding(String path, Read read) {
            this(Pattern.compile("/api/v1" + path), read);
        }
    }
}
