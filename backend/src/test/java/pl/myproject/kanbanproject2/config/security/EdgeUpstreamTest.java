package pl.myproject.kanbanproject2.config.security;

import org.apache.coyote.http11.Http11NioProtocol;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class EdgeUpstreamTest {
    private static final Path TEMPLATE = Path.of("..", "frontend", "nginx", "default.conf.template");
    private static final Path APP_PROPERTIES = Path.of("src", "main", "resources", "application.properties");
    private static final Pattern PROXY_PASS = Pattern.compile("(?m)^ *proxy_pass (.*);");
    private static final Pattern IDLE_TIMEOUT = Pattern.compile("(?m)^ *keepalive_timeout (\\d+)s;");

    @Test
    @DisplayName("the edge sends SNI to the API upstream")
    void sendsSni() throws IOException {
        assertThat(directives())
                .as("proxy_ssl_server_name defaults to off. Container Apps routes an internal "
                        + "ingress by SNI, so without this every proxied call is a 502 with a "
                        + "healthy API container behind it.")
                .contains("proxy_ssl_server_name on;");
    }

    @Test
    @DisplayName("the edge verifies the API's certificate against a trust anchor")
    void verifiesTheUpstreamCertificate() throws IOException {
        String template = directives();

        assertThat(template)
                .as("proxy_ssl_verify defaults to off, which leaves the hop encrypted and "
                        + "unauthenticated - the trade this deployment refused for Postgres when it "
                        + "chose sslmode=verify-full over require")
                .contains("proxy_ssl_verify on;");
        assertThat(template)
                .as("verification with no trust anchor configured is not verification")
                .contains("proxy_ssl_trusted_certificate ");
    }

    @Test
    @DisplayName("the edge sends the upstream the name the upstream answers to")
    void sendsTheUpstreamsOwnHost() throws IOException {
        String template = directives();

        assertThat(template)
                .as("a Container Apps ingress routes by Host. Forwarding the browser's Host to the "
                        + "API app's ingress gets its \"Unavailable\" page - a 404 that looks like "
                        + "a missing route in Spring and is not one.")
                .contains("proxy_set_header Host $proxy_host;");
        assertThat(template)
                .as("the browser's host still has to reach the application somehow, and this is "
                        + "the header that carries it once Host names the upstream")
                .contains("proxy_set_header X-Forwarded-Host $host;");
        assertThat(template)
                .as("a leftover `Host $host` on any proxied location is the same 404 on that path "
                        + "alone, which is worse than all of them because it looks like a routing "
                        + "bug in the application")
                .doesNotContain("proxy_set_header Host $host;");
    }

    @Test
    @DisplayName("the name being verified is the host the upstream resolved to")
    void verifiesTheNameItResolved() throws IOException {
        assertThat(directives()).contains("proxy_ssl_name $proxy_host;");
    }

    @Test
    @DisplayName("every proxied path goes through the upstream group, so connections to the API are reused")
    void reusesConnections() throws IOException {
        String template = directives();
        List<String> targets = PROXY_PASS.matcher(template).results().map(match -> match.group(1)).toList();

        assertThat(targets)
                .as("nginx keeps connections open for an upstream group only. A variable here opens a "
                        + "new one, with a new TLS handshake, for every request; a URI part, even a "
                        + "trailing slash, rewrites every path.")
                .isNotEmpty()
                .containsOnly("${API_SCHEME}://${API_HOST}");
        assertThat(template)
                .as("the group carries the API's own host name, because $proxy_host is the group's "
                        + "name and is what Host, SNI and the certificate check are made of")
                .contains("upstream ${API_HOST} {");
        assertThat(template)
                .as("without `resolve` the address is looked up once, at start, and an API that "
                        + "moves is a 502 until the edge restarts")
                .contains("server ${API_HOST}:${API_PORT} resolve ");
    }

    @Test
    @DisplayName("the edge lets go of an idle connection well before the API does")
    void closesAnIdleConnectionFirst() throws IOException {
        Matcher idle = IDLE_TIMEOUT.matcher(directives());
        assertThat(idle.find()).as("nginx's default is 60s, which is exactly the API's").isTrue();
        assertThat(Files.readString(APP_PROPERTIES, StandardCharsets.UTF_8))
                .as("the API sets its own idle timeout now, so that is the number to compare with below")
                .doesNotContain("server.tomcat.keep-alive-timeout", "server.tomcat.connection-timeout");

        assertThat(Duration.ofSeconds(Long.parseLong(idle.group(1))))
                .as("a POST sent down a connection the API is closing is a 502, and nginx does not retry it")
                .isLessThanOrEqualTo(Duration.ofMillis(new Http11NioProtocol().getKeepAliveTimeout()).dividedBy(2));
    }

    private static String directives() throws IOException {
        assertThat(TEMPLATE).as("the edge template has moved or gone").isRegularFile();
        return Files.readString(TEMPLATE, StandardCharsets.UTF_8).replaceAll("[ \\t]+", " ");
    }
}
