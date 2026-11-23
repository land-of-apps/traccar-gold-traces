package org.traccar.database;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.traccar.api.security.LoginService;
import org.traccar.config.Config;
import org.traccar.config.Keys;
import org.traccar.helper.LogAction;
import org.traccar.model.User;
import org.traccar.storage.DatabaseModule;
import org.traccar.storage.DatabaseStorage;
import org.traccar.storage.Storage;
import org.traccar.storage.query.Columns;
import org.traccar.storage.query.Condition;
import org.traccar.storage.query.Request;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Drives the OpenID callback the way a browser redirect does: a stand-in identity provider on a
 * local port answers the token and userinfo calls, the schema is the project's own Liquibase
 * changelog on an in-memory H2 database, and the assertions read the user rows back through the
 * storage layer. Nothing in the application is mocked apart from the servlet request object.
 */
public class OpenIdLoginProbeTest {

    private static final String EMAIL = "probe@example.com";

    private HttpServer identityProvider;
    private String issuer;
    private Storage storage;
    private HikariDataSource dataSource;
    private Config config;

    // What the identity provider will say about the user on the next callback.
    private String claimedName = "Probe User";
    private List<String> claimedGroups = List.of("staff");
    private boolean includeGroupsClaim = true;

    @BeforeEach
    public void setUp() throws Exception {
        identityProvider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        issuer = "http://127.0.0.1:" + identityProvider.getAddress().getPort();

        identityProvider.createContext("/token", exchange -> {
            String idToken = new PlainJWT(new JWTClaimsSet.Builder()
                    .issuer(issuer).subject("probe-subject").audience("traccar")
                    .expirationTime(new Date(System.currentTimeMillis() + 60000))
                    .issueTime(new Date()).build()).serialize();
            respond(exchange, "{\"access_token\":\"at-" + UUID.randomUUID() + "\",\"token_type\":\"Bearer\","
                    + "\"expires_in\":3600,\"id_token\":\"" + idToken + "\"}");
        });
        identityProvider.createContext("/userinfo", exchange -> {
            StringBuilder body = new StringBuilder("{\"sub\":\"probe-subject\",\"email\":\"" + EMAIL + "\","
                    + "\"name\":\"" + claimedName + "\"");
            if (includeGroupsClaim) {
                body.append(",\"groups\":[");
                for (int i = 0; i < claimedGroups.size(); i++) {
                    body.append(i > 0 ? "," : "").append('"').append(claimedGroups.get(i)).append('"');
                }
                body.append(']');
            }
            respond(exchange, body.append('}').toString());
        });
        identityProvider.start();

        config = new Config();
        config.setString(Keys.DATABASE_DRIVER, "org.h2.Driver");
        config.setString(Keys.DATABASE_URL, "jdbc:h2:mem:openidprobe" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        config.setString(Keys.DATABASE_USER, "sa");
        config.setString(Keys.DATABASE_PASSWORD, "");
        config.setString(Keys.WEB_URL, "http://localhost:8082");
        config.setString(Keys.OPENID_CLIENT_ID, "traccar");
        config.setString(Keys.OPENID_CLIENT_SECRET, "secret");
        config.setString(Keys.OPENID_AUTH_URL, issuer + "/auth");
        config.setString(Keys.OPENID_TOKEN_URL, issuer + "/token");
        config.setString(Keys.OPENID_USERINFO_URL, issuer + "/userinfo");

        dataSource = (HikariDataSource) DatabaseModule.provideDataSource(config);
        storage = new DatabaseStorage(config, dataSource, new ObjectMapper());
    }

    @AfterEach
    public void tearDown() {
        identityProvider.stop(0);
        dataSource.close();
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, String json) throws java.io.IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private OpenIdProvider provider() throws Exception {
        LoginService loginService = new LoginService(config, storage, null, null);
        return new OpenIdProvider(config, loginService, new LogAction(storage));
    }

    private void callback() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getSession()).thenReturn(mock(HttpSession.class));
        when(request.getRemoteAddr()).thenReturn("127.0.0.1");
        provider().handleCallback("code=abc&state=xyz", request);
    }

    private long seedUser(boolean administrator) throws Exception {
        User user = new User();
        user.setName("Seeded Name");
        user.setEmail(EMAIL);
        user.setAdministrator(administrator);
        return storage.addObject(user, new Request(new Columns.Exclude("id")));
    }

    private User storedUser() throws Exception {
        User user = storage.getObject(User.class, new Request(
                new Columns.All(), new Condition.Equals("email", EMAIL)));
        assertNotNull(user, "the user row should exist");
        return user;
    }

    // --- admin group configured -------------------------------------------------------------

    @Test
    public void aFirstLoginFromTheAdminGroupCreatesAnAdministrator() throws Exception {
        config.setString(Keys.OPENID_ADMIN_GROUP, "admins");
        claimedGroups = List.of("admins");
        callback();
        User user = storedUser();
        assertTrue(user.getAdministrator());
        assertEquals("Probe User", user.getName());
    }

    @Test
    public void anExistingUserAddedToTheAdminGroupBecomesAnAdministrator() throws Exception {
        config.setString(Keys.OPENID_ADMIN_GROUP, "admins");
        seedUser(false);
        claimedGroups = List.of("admins");
        callback();
        assertTrue(storedUser().getAdministrator(), "the provider now says admin, the row should follow");
    }

    @Test
    public void anExistingAdministratorRemovedFromTheAdminGroupIsDemoted() throws Exception {
        config.setString(Keys.OPENID_ADMIN_GROUP, "admins");
        seedUser(true);
        claimedGroups = List.of("staff");
        callback();
        assertFalse(storedUser().getAdministrator(), "the provider no longer says admin, the row should follow");
    }

    @Test
    public void aRenamedUserGetsTheNewNameOnLogin() throws Exception {
        config.setString(Keys.OPENID_ADMIN_GROUP, "admins");
        seedUser(false);
        claimedName = "Renamed User";
        callback();
        assertEquals("Renamed User", storedUser().getName());
    }

    // --- no admin group configured: the provider has no opinion on the flag -----------------

    @Test
    public void withoutAnAdminGroupAnExistingAdministratorStaysAnAdministrator() throws Exception {
        seedUser(true);
        callback();
        assertTrue(storedUser().getAdministrator(),
                "no admin group is configured, so OpenID must not touch the flag set by hand");
    }

    @Test
    public void withoutAnAdminGroupAnExistingPlainUserStaysAPlainUser() throws Exception {
        seedUser(false);
        callback();
        assertFalse(storedUser().getAdministrator());
    }

    // --- the groups claim is missing altogether ----------------------------------------------

    @Test
    public void aProviderThatSendsNoGroupsClaimStillLogsTheUserInWhenNoGroupIsRequired() throws Exception {
        includeGroupsClaim = false;
        callback();
        assertFalse(storedUser().getAdministrator());
    }

    @Test
    public void aProviderThatSendsNoGroupsClaimIsRefusedWhenAnAllowGroupIsRequired() throws Exception {
        config.setString(Keys.OPENID_ALLOW_GROUP, "staff");
        config.setString(Keys.OPENID_ADMIN_GROUP, "admins");
        includeGroupsClaim = false;
        assertThrows(GeneralSecurityException.class, this::callback,
                "no groups means no membership of the allow group: a refusal, not a crash");
    }
}
