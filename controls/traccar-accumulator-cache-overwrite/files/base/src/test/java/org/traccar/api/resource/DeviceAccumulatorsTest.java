package org.traccar.api.resource;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.traccar.api.ApiTestServer;
import org.traccar.handler.DistanceHandler;
import org.traccar.model.Device;
import org.traccar.model.Position;
import org.traccar.session.cache.CacheManager;
import org.traccar.storage.Storage;
import org.traccar.storage.query.Columns;
import org.traccar.storage.query.Condition;
import org.traccar.storage.query.Request;

import java.net.http.HttpResponse;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Resetting a device's accumulators (total distance, engine hours) through
 * PUT /api/devices/{id}/accumulators, against the real web server and H2, and what the cache holds
 * for the device afterwards.
 *
 * Each test gets its own device, created and placed in the cache before the test starts, the way a
 * connected device is held while it reports. The cache loads a device's linked objects in an order
 * that varies from one JVM run to the next (CacheManager iterates a Set.of), so that step is kept
 * out of the test bodies to keep their recordings comparable between runs.
 */
public class DeviceAccumulatorsTest {

    private static final String ADMIN_EMAIL = "admin@example.com";
    private static final String ADMIN_PASSWORD = "admin-password";

    private static final AtomicInteger COUNTER = new AtomicInteger();

    private static ApiTestServer server;
    private static Storage storage;
    private static CacheManager cacheManager;
    private static String adminCookie;

    private long deviceId;
    private final Object cacheKey = new Object();

    @BeforeAll
    public static void startServer() throws Exception {
        server = ApiTestServer.start("device-accumulators-test");
        storage = server.injector().getInstance(Storage.class);
        cacheManager = server.injector().getInstance(CacheManager.class);
        HttpResponse<String> response = server.register("admin", ADMIN_EMAIL, ADMIN_PASSWORD, null);
        assertEquals(200, response.statusCode(), response.body());
        adminCookie = server.login(ADMIN_EMAIL, ADMIN_PASSWORD);
    }

    @AfterAll
    public static void stopServer() throws Exception {
        if (server != null) {
            server.stop();
        }
    }

    @BeforeEach
    public void createAndHoldDevice() throws Exception {
        int number = COUNTER.incrementAndGet();
        HttpResponse<String> response = server.postJson("/devices",
                "{\"name\":\"device " + number + "\",\"uniqueId\":\"acc-" + number + "\"}", adminCookie);
        assertEquals(200, response.statusCode(), response.body());
        deviceId = new ObjectMapper().readTree(response.body()).get("id").asLong();
        cacheManager.addDevice(deviceId, cacheKey);
    }

    @AfterEach
    public void releaseDevice() {
        cacheManager.removeDevice(deviceId, cacheKey);
    }

    private Position position(Date fixTime, Date serverTime, double totalDistance) {
        Position position = new Position();
        position.setDeviceId(deviceId);
        position.setProtocol("test");
        position.setValid(true);
        position.setLatitude(52.0);
        position.setLongitude(13.0);
        position.setFixTime(fixTime);
        position.setDeviceTime(fixTime);
        position.setServerTime(serverTime);
        position.set(Position.KEY_TOTAL_DISTANCE, totalDistance);
        position.set(Position.KEY_HOURS, 3600000L);
        return position;
    }

    /** Stores a position as the device's latest one, and hands the cache the same object, as the pipeline would. */
    private Position storeLatest(Position position) throws Exception {
        position.setId(storage.addObject(position, new Request(new Columns.Exclude("id"))));
        Device device = new Device();
        device.setId(deviceId);
        device.setPositionId(position.getId());
        storage.updateObject(device, new Request(
                new Columns.Include("positionId"), new Condition.Equals("id", deviceId)));
        cacheManager.updatePosition(position);
        return position;
    }

    private Device device() throws Exception {
        return storage.getObject(Device.class, new Request(new Columns.All(), new Condition.Equals("id", deviceId)));
    }

    private Position latestPosition() throws Exception {
        return storage.getObject(Position.class, new Request(
                new Columns.All(), new Condition.LatestPositions(deviceId)));
    }

    private HttpResponse<String> reset(String cookie) throws Exception {
        return server.putJson("/devices/" + deviceId + "/accumulators",
                "{\"deviceId\":" + deviceId + ",\"totalDistance\":0,\"hours\":0}", cookie);
    }

    /** The next position from the device, 100 meters east, run through the distance handler. */
    private Position nextPositionThroughDistanceHandler() {
        Position next = new Position();
        next.setDeviceId(deviceId);
        next.setValid(true);
        next.setLatitude(52.0);
        next.setLongitude(13.00146);
        next.setFixTime(new Date());
        server.injector().getInstance(DistanceHandler.class).onPosition(next, filtered -> { });
        return next;
    }

    @Test
    public void testResetStoresNewPositionAndMovesDevice() throws Exception {
        Date fixTime = new Date(System.currentTimeMillis() - 60000);
        Position stored = storeLatest(position(fixTime, fixTime, 1000.0));

        HttpResponse<String> response = reset(adminCookie);
        assertEquals(204, response.statusCode(), response.body());

        Device device = device();
        assertNotEquals(stored.getId(), device.getPositionId(), "the device must point at a new position row");
        Position latest = latestPosition();
        assertEquals(device.getPositionId(), latest.getId());
        assertEquals(0.0, latest.getDouble(Position.KEY_TOTAL_DISTANCE));
        assertEquals(0L, latest.getLong(Position.KEY_HOURS));
        assertEquals(fixTime, latest.getFixTime(), "the reset copy keeps the fix time of the original");

        Position original = storage.getObject(Position.class, new Request(
                new Columns.All(), new Condition.Equals("id", stored.getId())));
        assertNotNull(original, "the original position row is kept");
        assertEquals(1000.0, original.getDouble(Position.KEY_TOTAL_DISTANCE));
    }

    @Test
    public void testResetReplacesCachedPositionWhileDeviceIsHeld() throws Exception {
        Date fixTime = new Date(System.currentTimeMillis() - 60000);
        storeLatest(position(fixTime, fixTime, 1000.0));
        assertEquals(1000.0, cacheManager.getPosition(deviceId).getDouble(Position.KEY_TOTAL_DISTANCE));

        assertEquals(204, reset(adminCookie).statusCode());

        Position cached = cacheManager.getPosition(deviceId);
        assertEquals(0.0, cached.getDouble(Position.KEY_TOTAL_DISTANCE),
                "the cache must hold the reset position while the device stays connected");
        Position next = nextPositionThroughDistanceHandler();
        assertTrue(next.getDouble(Position.KEY_TOTAL_DISTANCE) < 200,
                "the next position continues from the reset total, was " + next.getDouble(Position.KEY_TOTAL_DISTANCE));
    }

    @Test
    public void testResetReplacesCachedPositionStoredWithTruncatedServerTime() throws Exception {
        // The position the pipeline holds in memory carries a server time with milliseconds. A
        // database whose TIMESTAMP column keeps whole seconds (MySQL's default) returns the stored
        // row with an earlier server time. H2 keeps the milliseconds, so the row is stored truncated
        // here to reproduce what such a database returns.
        long second = (System.currentTimeMillis() / 1000) * 1000 - 60000;
        Date fixTime = new Date(second + 750);
        Position row = position(fixTime, new Date(second), 1000.0);
        row.setId(storage.addObject(row, new Request(new Columns.Exclude("id"))));
        Device device = new Device();
        device.setId(deviceId);
        device.setPositionId(row.getId());
        storage.updateObject(device, new Request(
                new Columns.Include("positionId"), new Condition.Equals("id", deviceId)));
        Position live = position(fixTime, new Date(second + 750), 1000.0);
        live.setId(row.getId());
        cacheManager.updatePosition(live);
        assertEquals(live.getServerTime(), cacheManager.getPosition(deviceId).getServerTime());

        assertEquals(204, reset(adminCookie).statusCode());

        Position cached = cacheManager.getPosition(deviceId);
        assertEquals(0.0, cached.getDouble(Position.KEY_TOTAL_DISTANCE),
                "the cache must hold the reset position, not the one from before the reset");
        Position next = nextPositionThroughDistanceHandler();
        assertTrue(next.getDouble(Position.KEY_TOTAL_DISTANCE) < 200,
                "the next position continues from the reset total, was " + next.getDouble(Position.KEY_TOTAL_DISTANCE));
    }

    @Test
    public void testResetRefusedWithoutDevicePermission() throws Exception {
        Date fixTime = new Date(System.currentTimeMillis() - 60000);
        Position stored = storeLatest(position(fixTime, fixTime, 1000.0));

        int number = COUNTER.incrementAndGet();
        String email = "viewer" + number + "@example.com";
        assertEquals(200, server.register("viewer " + number, email, "viewer-password", adminCookie).statusCode());
        String viewerCookie = server.login(email, "viewer-password");

        HttpResponse<String> response = reset(viewerCookie);
        assertEquals(400, response.statusCode(), "a user without permission to the device is refused");
        assertEquals(stored.getId(), device().getPositionId(), "nothing is stored for a refused reset");
    }

    @Test
    public void testResetRefusedWhenDeviceHasNoPosition() throws Exception {
        HttpResponse<String> response = reset(adminCookie);
        assertEquals(400, response.statusCode(), "a device that never reported a position has nothing to reset");
    }

}
