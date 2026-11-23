package org.traccar.storage;

import org.junit.jupiter.api.Test;
import org.traccar.model.Device;
import org.traccar.model.Permission;
import org.traccar.model.User;
import org.traccar.storage.query.Columns;
import org.traccar.storage.query.Condition;
import org.traccar.storage.query.Request;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The in-memory store is what a database-less deployment runs on. Every device connection and
 * every API request reads and writes it from its own thread, so the probe does the same: writers
 * add devices and grant permissions while readers list them, and nothing may blow up in between.
 */
public class MemoryStorageConcurrencyProbeTest {

    private static final int WRITERS = 4;
    private static final int READERS = 4;
    private static final int OBJECTS_PER_WRITER = 500;

    @Test
    public void listingDevicesWhileOtherThreadsAddThemDoesNotFail() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        long userId = storage.addObject(new User(), new Request(new Columns.Exclude("id")));

        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(WRITERS + READERS);
        ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
        List<Thread> threads = new ArrayList<>();

        for (int w = 0; w < WRITERS; w++) {
            threads.add(new Thread(() -> {
                try {
                    start.await();
                    for (int i = 0; i < OBJECTS_PER_WRITER; i++) {
                        Device device = new Device();
                        device.setName("device");
                        device.setUniqueId(Thread.currentThread().getName() + "-" + i);
                        long deviceId = storage.addObject(device, new Request(new Columns.Exclude("id")));
                        storage.addPermission(new Permission(User.class, userId, Device.class, deviceId));
                    }
                } catch (Throwable e) {
                    failures.add(e);
                } finally {
                    done.countDown();
                }
            }, "writer-" + w));
        }
        for (int r = 0; r < READERS; r++) {
            threads.add(new Thread(() -> {
                try {
                    start.await();
                    while (done.getCount() > READERS) {
                        storage.getObjects(Device.class, new Request(
                                new Columns.All(),
                                new Condition.Permission(User.class, userId, Device.class)));
                        storage.getObjects(Device.class, new Request(new Columns.All()));
                    }
                } catch (Throwable e) {
                    failures.add(e);
                } finally {
                    done.countDown();
                }
            }, "reader-" + r));
        }

        threads.forEach(Thread::start);
        start.countDown();
        assertTrue(done.await(60, TimeUnit.SECONDS), "the threads should finish");

        assertTrue(failures.isEmpty(), "no thread should fail, first failure: " + failures.peek());
        assertEquals(WRITERS * OBJECTS_PER_WRITER,
                storage.getObjects(Device.class, new Request(new Columns.All())).size());
    }

    @Test
    public void updatingAnObjectThatIsNotThereChangesNothing() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        Device existing = new Device();
        existing.setName("kept");
        long id = storage.addObject(existing, new Request(new Columns.Exclude("id")));

        Device ghost = new Device();
        ghost.setId(id + 1000);
        ghost.setName("ghost");
        storage.updateObject(ghost, new Request(
                new Columns.Include("name"), new Condition.Equals("id", ghost.getId())));

        List<Device> devices = storage.getObjects(Device.class, new Request(new Columns.All()));
        assertEquals(1, devices.size());
        assertEquals("kept", devices.get(0).getName());
    }
}
