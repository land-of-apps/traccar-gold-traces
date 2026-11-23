package org.traccar.api.resource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.traccar.api.ApiTestServer;
import org.traccar.model.Device;
import org.traccar.model.Position;
import org.traccar.storage.Storage;
import org.traccar.storage.query.Columns;
import org.traccar.storage.query.Condition;
import org.traccar.storage.query.Request;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Memory mode (database.memory=true), where positions live in MemoryStorage instead of a database.
 * Positions are stored the way the pipeline stores them: DatabaseHandler hands the position to
 * PositionBatchWriter, which calls Storage.addObject and gives the returned id back to the
 * position, and PostProcessHandler then points the device at it.
 */
class MemoryModePositionHistoryTest {

    private static final Request INSERT = new Request(new Columns.Exclude("id"));

    private static ApiTestServer server;
    private static String authorization;
    private static Storage storage;
    private static long deviceId;
    private static long otherDeviceId;

    @BeforeAll
    static void startServer() throws Exception {
        server = ApiTestServer.startInMemoryMode();
        HttpResponse<String> registration = server.register("Admin", "admin@example.com", "secret", null);
        assertEquals(200, registration.statusCode(), registration.body());
        authorization = "Bearer " + server.token(idOf(registration.body()));
        storage = server.injector().getInstance(Storage.class);
        deviceId = createDevice("tracker-1", "111111");
        otherDeviceId = createDevice("tracker-2", "222222");
    }

    @AfterAll
    static void stopServer() throws Exception {
        if (server != null) {
            server.stop();
        }
    }

    private static long idOf(String json) {
        return Long.parseLong(json.replaceAll(".*?\"id\":(\\d+).*", "$1"));
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return server.send(server.request(path, null).header("Authorization", authorization).GET());
    }

    private static long createDevice(String name, String uniqueId) throws Exception {
        HttpResponse<String> response = server.send(server.request("/devices", null)
                .header("Authorization", authorization)
                .header("Content-Type", "application/json")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                        "{\"name\":\"" + name + "\",\"uniqueId\":\"" + uniqueId + "\"}")));
        assertEquals(200, response.statusCode(), response.body());
        return idOf(response.body());
    }

    /** Stores a position and points the device at it, as the position pipeline does. */
    private static long report(long device, Date fixTime) throws Exception {
        Position position = new Position();
        position.setDeviceId(device);
        position.setProtocol("test");
        position.setTime(fixTime);
        position.setValid(true);
        position.setLatitude(10);
        position.setLongitude(20);
        long id = storage.addObject(position, INSERT);
        position.setId(id);
        Device update = new Device();
        update.setId(device);
        update.setPositionId(id);
        storage.updateObject(update, new Request(
                new Columns.Include("positionId"), new Condition.Equals("id", device)));
        return id;
    }

    private static Date minutesAgo(int minutes) {
        return Date.from(Instant.now().minus(minutes, ChronoUnit.MINUTES));
    }

    private static String history(long device) throws Exception {
        String from = Instant.now().minus(1, ChronoUnit.DAYS).toString();
        String to = Instant.now().plus(1, ChronoUnit.HOURS).toString();
        HttpResponse<String> response = get(
                "/positions?deviceId=" + device + "&from=" + from + "&to=" + to);
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }

    @Test
    void theTrailOfWhereADeviceHasBeenIsStillThere() throws Exception {
        long device = createDevice("trail", "trail-1");
        report(device, minutesAgo(30));
        report(device, minutesAgo(20));
        report(device, minutesAgo(10));

        assertEquals(3, history(device).split("\"deviceId\"", -1).length - 1,
                "three reports from one device over the last half hour should all be in the"
                        + " history the reports screen reads");
    }

    @Test
    void aPositionIdHandedBackByTheStoreCanStillBeFetched() throws Exception {
        long device = createDevice("fetch", "fetch-1");
        long firstId = report(device, minutesAgo(30));
        report(device, minutesAgo(10));

        HttpResponse<String> response = get("/positions?id=" + firstId);
        assertEquals(200, response.statusCode(),
                "asking for a position by the id the store handed back should answer with that"
                        + " position, not fail: " + response.body());
        assertTrue(response.body().contains("\"id\":" + firstId), response.body());
    }

    @Test
    void aDelayedReportThatArrivesOutOfOrderIsKept() throws Exception {
        long device = createDevice("delayed", "delayed-1");
        report(device, minutesAgo(10));
        long delayedId = report(device, minutesAgo(25));

        Position stored = storage.getObject(Position.class, new Request(
                new Columns.All(), new Condition.Equals("id", delayedId)));
        assertTrue(stored != null,
                "a report that reaches the server late, with an older fix time than the one"
                        + " already held, is still accepted and given an id, so it should be"
                        + " readable under that id rather than silently discarded");
    }

    @Test
    void eachDeviceStillHasItsLatestPosition() throws Exception {
        report(deviceId, minutesAgo(5));
        report(otherDeviceId, minutesAgo(5));

        HttpResponse<String> response = get("/positions");
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.body().contains("\"deviceId\":" + deviceId)
                        && response.body().contains("\"deviceId\":" + otherDeviceId),
                "the live view should still show the latest position of every device: "
                        + response.body());
    }

}
