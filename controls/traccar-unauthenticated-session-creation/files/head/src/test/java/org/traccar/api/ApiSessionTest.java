package org.traccar.api;

import com.google.inject.Guice;
import com.google.inject.Injector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.traccar.Main;
import org.traccar.MainModule;
import org.traccar.helper.DateUtil;
import org.traccar.storage.DatabaseModule;
import org.traccar.web.WebModule;
import org.traccar.web.WebServer;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Date;
import java.util.Optional;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The REST API's session handling, driven over HTTP against the real web server (Jetty, Jersey,
 * the Guice injector, H2 in memory with the project's own schema). Covers the security request
 * filter: who gets a session, who is served from one, who is refused.
 */
public class ApiSessionTest {

    private static final String EMAIL = "admin@example.com";
    private static final String PASSWORD = "admin-password";

    private static WebServer webServer;
    private static String baseUrl;

    @BeforeAll
    public static void startServer() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        Path root = Files.createTempDirectory("traccar-api-test");
        Properties properties = new Properties();
        properties.setProperty("database.driver", "org.h2.Driver");
        properties.setProperty("database.url", "jdbc:h2:mem:api-session-test;DB_CLOSE_DELAY=-1");
        properties.setProperty("database.user", "sa");
        properties.setProperty("database.password", "");
        properties.setProperty("web.port", String.valueOf(port));
        properties.setProperty("web.path", Files.createDirectories(root.resolve("web")).toString());
        properties.setProperty("web.override", root.resolve("override").toString());
        properties.setProperty("logger.console", "true");
        Path configFile = root.resolve("traccar.xml");
        try (var out = Files.newOutputStream(configFile)) {
            properties.storeToXML(out, null);
        }

        Injector injector = Guice.createInjector(
                new MainModule(configFile.toString()), new DatabaseModule(), new WebModule());
        // Jersey resources get their dependencies through WebInjectionManagerFactory, which bridges
        // to Main's injector. Main.run is not used here because it also starts every protocol port.
        Field field = Main.class.getDeclaredField("injector");
        field.setAccessible(true);
        field.set(null, injector);

        webServer = injector.getInstance(WebServer.class);
        webServer.start();
        baseUrl = "http://localhost:" + port + "/api";

        // The first user registered on an empty server becomes the administrator.
        HttpResponse<String> response = send(HttpRequest.newBuilder(URI.create(baseUrl + "/users"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"name\":\"admin\",\"email\":\"" + EMAIL + "\",\"password\":\"" + PASSWORD + "\"}")));
        assertEquals(200, response.statusCode(), response.body());
    }

    @AfterAll
    public static void stopServer() throws Exception {
        if (webServer != null) {
            webServer.stop();
        }
    }

    private static HttpResponse<String> send(HttpRequest.Builder builder) throws IOException, InterruptedException {
        return HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(String path, String cookie) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path)).GET();
        if (cookie != null) {
            builder.header("Cookie", cookie);
        }
        return send(builder);
    }

    private static HttpResponse<String> postForm(
            String path, String body, String cookie) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (cookie != null) {
            builder.header("Cookie", cookie);
        }
        return send(builder);
    }

    private static Optional<String> sessionCookie(HttpResponse<?> response) {
        return response.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith("JSESSIONID="))
                .map(value -> value.substring(0, value.indexOf(';')))
                .findFirst();
    }

    private static String login() throws IOException, InterruptedException {
        HttpResponse<String> response = postForm("/session", "email=" + EMAIL + "&password=" + PASSWORD, null);
        assertEquals(200, response.statusCode(), response.body());
        return sessionCookie(response).orElseThrow();
    }

    @Test
    public void testUnauthenticatedRequestRefusedWithoutSession() throws Exception {
        HttpResponse<String> response = get("/devices", null);
        assertEquals(401, response.statusCode());
        assertTrue(sessionCookie(response).isEmpty(), "a refused anonymous request must not be given a session");
    }

    @Test
    public void testPermitAllRequestWithoutSession() throws Exception {
        HttpResponse<String> response = get("/server", null);
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(sessionCookie(response).isEmpty(), "a public endpoint must not give an anonymous caller a session");
    }

    @Test
    public void testSessionLoginThenRequest() throws Exception {
        String cookie = login();
        HttpResponse<String> response = get("/devices", cookie);
        assertEquals(200, response.statusCode(), response.body());
    }

    @Test
    public void testBasicAuthorizationWithoutSession() throws Exception {
        String credentials = Base64.getEncoder().encodeToString(
                (EMAIL + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpResponse<String> response = send(HttpRequest.newBuilder(URI.create(baseUrl + "/devices"))
                .header("Authorization", "Basic " + credentials).GET());
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(sessionCookie(response).isEmpty(), "header authentication must not create a session");
    }

    @Test
    public void testExpiredTokenLoginRefused() throws Exception {
        String cookie = login();
        String expiration = DateUtil.formatDate(new Date(System.currentTimeMillis() + 1500));
        HttpResponse<String> token = postForm("/session/token",
                "expiration=" + URLEncoder.encode(expiration, StandardCharsets.UTF_8), cookie);
        assertEquals(200, token.statusCode(), token.body());

        HttpResponse<String> tokenLogin = get("/session?token=" + token.body(), null);
        assertEquals(200, tokenLogin.statusCode(), tokenLogin.body());
        String tokenCookie = sessionCookie(tokenLogin).orElseThrow();
        assertEquals(200, get("/devices", tokenCookie).statusCode());

        Thread.sleep(2000);
        HttpResponse<String> afterExpiration = get("/devices", tokenCookie);
        assertEquals(401, afterExpiration.statusCode(), "a login whose expiration has passed must be refused");
    }

    @Test
    public void testAnonymousSessionCookieRefused() throws Exception {
        HttpResponse<String> response = get("/session", null);
        assertEquals(404, response.statusCode());
        String cookie = sessionCookie(response).orElseThrow();
        assertEquals(401, get("/devices", cookie).statusCode());
    }

    @Test
    public void testLogoutClearsLogin() throws Exception {
        String cookie = login();
        HttpResponse<String> logout = send(HttpRequest.newBuilder(URI.create(baseUrl + "/session"))
                .header("Cookie", cookie).DELETE());
        assertEquals(204, logout.statusCode(), logout.body());
        assertEquals(401, get("/devices", cookie).statusCode());
        assertFalse(sessionCookie(logout).isPresent());
    }

}
