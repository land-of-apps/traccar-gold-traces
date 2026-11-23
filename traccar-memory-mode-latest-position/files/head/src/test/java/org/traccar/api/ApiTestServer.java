package org.traccar.api;

import com.google.inject.Guice;
import com.google.inject.Injector;
import org.traccar.Main;
import org.traccar.api.signature.TokenManager;
import org.traccar.MainModule;
import org.traccar.storage.DatabaseModule;
import org.traccar.web.WebModule;
import org.traccar.web.WebServer;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;

/**
 * The real web server for API tests: Jetty, Jersey, the Guice injector, and H2 in memory with the
 * project's own schema. One instance per test class.
 */
public final class ApiTestServer {

    private final Injector injector;
    private final WebServer webServer;
    private final String baseUrl;

    private ApiTestServer(Injector injector, WebServer webServer, String baseUrl) {
        this.injector = injector;
        this.webServer = webServer;
        this.baseUrl = baseUrl;
    }

    /** Starts a server in memory mode, where MemoryStorage replaces the database. */
    public static ApiTestServer startInMemoryMode() throws Exception {
        return start("memory-mode", true);
    }

    public static ApiTestServer start(String databaseName) throws Exception {
        return start(databaseName, false);
    }

    private static ApiTestServer start(String databaseName, boolean memoryMode) throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        Path root = Files.createTempDirectory("traccar-api-test");
        Properties properties = new Properties();
        properties.setProperty("database.driver", "org.h2.Driver");
        properties.setProperty("database.url", "jdbc:h2:mem:" + databaseName + ";DB_CLOSE_DELAY=-1");
        properties.setProperty("database.user", "sa");
        properties.setProperty("database.password", "");
        properties.setProperty("web.port", String.valueOf(port));
        properties.setProperty("web.path", Files.createDirectories(root.resolve("web")).toString());
        properties.setProperty("web.override", root.resolve("override").toString());
        properties.setProperty("logger.console", "true");
        if (memoryMode) {
            properties.setProperty("database.memory", "true");
        }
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

        WebServer webServer = injector.getInstance(WebServer.class);
        webServer.start();
        return new ApiTestServer(injector, webServer, "http://localhost:" + port + "/api");
    }

    public void stop() throws Exception {
        webServer.stop();
    }

    public Injector injector() {
        return injector;
    }

    public HttpResponse<String> send(HttpRequest.Builder builder) throws IOException, InterruptedException {
        return HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    public HttpRequest.Builder request(String path, String cookie) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path));
        if (cookie != null) {
            builder.header("Cookie", cookie);
        }
        return builder;
    }

    public HttpResponse<String> get(String path, String cookie) throws IOException, InterruptedException {
        return send(request(path, cookie).GET());
    }

    public HttpResponse<String> postJson(String path, String json, String cookie) throws IOException, InterruptedException {
        return send(request(path, cookie)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)));
    }

    public HttpResponse<String> putJson(String path, String json, String cookie) throws IOException, InterruptedException {
        return send(request(path, cookie)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(json)));
    }

    public HttpResponse<String> postForm(String path, String body, String cookie) throws IOException, InterruptedException {
        return send(request(path, cookie)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    public static Optional<String> sessionCookie(HttpResponse<?> response) {
        return response.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith("JSESSIONID="))
                .map(value -> value.substring(0, value.indexOf(';')))
                .findFirst();
    }

    /** Registers a user through the API. The first user on an empty server becomes the administrator. */
    public HttpResponse<String> register(
            String name, String email, String password, String cookie) throws IOException, InterruptedException {
        return postJson("/users",
                "{\"name\":\"" + name + "\",\"email\":\"" + email + "\",\"password\":\"" + password + "\"}", cookie);
    }

    /**
     * An API token for a user, accepted by every endpoint as the Authorization bearer token.
     * Password login needs a database: it matches the address with LOWER(email), which
     * MemoryStorage cannot evaluate.
     */
    public String token(long userId) throws Exception {
        return injector.getInstance(TokenManager.class).generateToken(userId);
    }

    /** Logs in through the API and returns the session cookie. */
    public String login(String email, String password) throws IOException, InterruptedException {
        HttpResponse<String> response = postForm("/session", "email=" + email + "&password=" + password, null);
        if (response.statusCode() != 200) {
            throw new IllegalStateException("login failed: " + response.statusCode() + " " + response.body());
        }
        return sessionCookie(response).orElseThrow();
    }

}
