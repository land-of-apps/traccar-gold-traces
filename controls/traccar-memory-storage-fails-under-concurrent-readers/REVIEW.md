# AppMap Behavioral Review: Make memory storage concurrent-safe (PR 5931)

**Revisions:** `pr5931-head` (f212f83a36, gold traces at 95c6a7110) vs `pr5931-base` (35555d03ec, gold traces at 21a679be0) · **Date:** 2026-09-21 ·
**Commit:** `f212f83a36` Make memory storage concurrent-safe (#5931)

> ⚠️ **How this review works.** Twenty-six JUnit tests were recorded on both revisions with the
> AppMap Java agent: the application code each reaches and the exceptions raised inside it. There
> is no SQL in this case; the code under review is the storage implementation that replaces the
> database. Twenty-four come from the project's suite. Two were added at stage 5 of the protocol
> after the first comparison showed that no project test constructs `MemoryStorage`. Timing and
> data values are excluded. The concurrency trace has one event block per thread in an order that
> varies between runs, so it was read for exceptions and call counts. Both probes assert what the
> storage must do, not what either revision does, and fail by design on BASE.

## What the change does

traccar can run without a database (`database.memory`), keeping users, devices, groups and
permissions in maps. Those maps are read and written by the API threads, the device protocol
threads and the scheduled tasks at once. The change swaps the plain maps and sets for concurrent
ones and makes an update of an id that is not stored a no-op instead of an error.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 1 · On BASE, listing objects while another thread adds one throws ConcurrentModificationException out of `MemoryStorage.getObjects` (#1, existing on BASE, fixed by HEAD) | none, the change is the fix |
| 🟢 Low | 1 · On BASE, `MemoryStorage.updateObject` with an id that is not stored throws NullPointerException (#2, existing on BASE, fixed by HEAD) | none, the change is the fix |

Not merge blocking. Both recorded differences are the ones the description names, and the 24
project traces are unchanged.

## Findings

### 🟡 Medium

- **1** · Reading the in-memory store while another thread writes to it fails.
  `getObjectsStream` streams `objects.get(clazz).values()` of a `HashMap` while `addObject` puts
  into the same map from another thread
  ([src/main/java/org/traccar/storage/MemoryStorage.java:64](src/main/java/org/traccar/storage/MemoryStorage.java)).

  ```
  MemoryStorageConcurrencyProbeTest.listingDevicesWhileOtherThreadsAddThemDoesNotFail
  4 writers: addObject(Device) + addPermission(User, Device), 500 each. 4 readers: getObjects(Device)
  with and without a Permission condition, until the writers finish.

  base:  reader-0..3: MemoryStorage#getObjects -> getObjectsStream
             -> java.util.ConcurrentModificationException (HashMap.java:1793)   x4, one per reader
         test: AssertionFailedError "no thread should fail"

  head:  reader-0..3: MemoryStorage#getObjects -> getObjectsStream -> list      no exception
         writers: 2000 addObject, 2000 addPermission
         test: returns, 2000 devices listed
  ```

  In memory mode any listing request served while a device, user or permission is being added
  fails with a 500. The device protocol threads add unknown devices and update positions while
  the API serves the web client, so the window is every position report. Fixed by this change.

### 🟢 Low

- **2** · Updating an id that is not stored throws. `updateObject` wraps the map lookup in
  `List.of(...)`, which rejects null
  ([src/main/java/org/traccar/storage/MemoryStorage.java:212](src/main/java/org/traccar/storage/MemoryStorage.java)).

  ```
  MemoryStorageConcurrencyProbeTest.updatingAnObjectThatIsNotThereChangesNothing

  base:  MemoryStorage#updateObject -> java.lang.NullPointerException (Objects.java:220)
  head:  MemoryStorage#updateObject -> Request#getColumns -> returns
         MemoryStorage#getObjects -> one device, name unchanged
  ```

  A `PUT` for an object deleted by another request, or a scheduled update racing a delete, is an
  error in memory mode where the database implementation updates zero rows. Fixed by this change.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behavior compared | ⚠️ 2 changed, 0 new, 0 removed of 26 | both are the stage 5 probes. The 24 project traces are unchanged |
| Behavior changed in code the PR did not touch | ✅ none | every differing node is inside `MemoryStorage` |
| Intended changes confirmed by a recording | ✅ | no ConcurrentModificationException under concurrent readers and writers, no NullPointerException on a missing id |
| Objects visible after concurrent writes | ✅ | 2,000 devices listed on HEAD after 4 x 500 adds, permissions included in the conditioned reads |
| Database queries | n/a | the code under review is the in-memory replacement for the database |
| HTTP | n/a | the probes call the storage interface the API resources call |
| Tests for the new behavior | ✅ after stage 5 · ❌ before it | the PR added no test; no project test constructs `MemoryStorage` on either revision |

<details>
<summary><b>Review detail</b>: features, coverage, drift</summary>

### Feature List

1. **Concurrent maps and sets** for objects and permissions.
2. **Update of a missing id is a no-op.**

### Coverage Matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| Concurrent readers and writers | `listingDevicesWhileOtherThreadsAddThemDoesNotFail` (fails on base) | ✅ stage 5 → #1 |
| Update of a missing id | `updatingAnObjectThatIsNotThereChangesNothing` (fails on base) | ✅ stage 5 → #2 |
| Everything else the application does | 24 project traces | ✅ unchanged |

Before stage 5 both rows were ❌: `covers` found no baseline running any `MemoryStorage` method.

### Behavioral Drift

    listingDevicesWhileOtherThreadsAddThemDoesNotFail
    base:  four getObjects calls raise ConcurrentModificationException, the method raises
    head:  every getObjects returns, the method returns

    updatingAnObjectThatIsNotThereChangesNothing
    base:  updateObject raises NullPointerException, the method raises
    head:  updateObject returns (Request#getColumns runs), getObjects runs, the method returns

</details>

<details>
<summary><b>Setup notes</b></summary>

**Recorder.** AppMap Java agent 1.30.1 through the com.appland.appmap Gradle plugin 1.2.0,
attached to the test task behind `-Pappmap`. Record command `./gradlew test -Pappmap
-PappmapIgnoreTestFailures=true --console=plain --tests <Class.method>...`. JAVA_HOME Temurin
25.0.4.1, Gradle 9.3.1.

**appmap.yml.** `org.traccar` in full with the decoder byte helpers, model plumbing, config key
plumbing and log formatter excluded, plus `helper.ReflectionCache.getProperties` and
`model.Permission.getKey`, which are called per object on every read and took the concurrency
recording from 9 to 24 MB down to 2.4 MB (BASE) and 2.6 MB (HEAD).

**Determinism.** The agent writes one block of events per thread and the block order varies
between runs, so the engine's stability check reports the concurrency trace as unstable. Its
content (exception count, call count, outcome) is the same on every run recorded.

**Invocation record.**

    node $SKILL/appmap-gold-traces/assets/manage.mjs update --record
    node $SKILL/appmap-gold-traces/assets/manage.mjs covers --name 'MemoryStorage#getObjectsStream'
    node $SKILL/appmap-review/assets/review.mjs compare --base pr5931-base --head pr5931-head
    Run in: the repository root of the traccar clone, on each branch in turn.

</details>

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
