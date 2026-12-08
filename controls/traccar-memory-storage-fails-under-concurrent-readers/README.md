# traccar: the in-memory store fails when one thread lists what another is adding

<!-- cover:start -->
## At a glance

In memory mode, Traccar's store kept devices in a plain HashMap. Listing devices while other threads added them crashed the readers with `ConcurrentModificationException`, and updating an object that wasn't there threw a null pointer. The fix made the store safe for concurrent use. **Resiliency (concurrency), data access.** Control: found blind on BASE; HEAD is the fix.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before the fix** (BASE): all four readers' `getObjects` calls raise `ConcurrentModificationException`.

![sequence-base](diagrams/sequence-base.png)

**After the fix** (HEAD): the same reads return lists and the test passes.

![sequence-head](diagrams/sequence-head.png)

## Reproduce it

```sh
./reproduce.sh            # rebuild both commits and compare the committed recordings
RECORD=1 ./reproduce.sh   # also re-run the tests and re-record
```

Full requirements and steps: [Reproduce the review](#reproduce-the-review).

---
<!-- cover:end -->

track          control, known defect, HEAD is the fix; the review found it blind on BASE
    upstream       traccar/traccar
    what it is     GPS tracking server: device protocol decoders, a REST API for users, devices,
                   groups and positions, a permissions model, and a storage layer with two
                   implementations, JDBC over a database and MemoryStorage for `database.memory`
    stack          Java 17 target, Gradle 9.3.1, Jersey 3 on Jetty 12, Netty for the device
                   protocols, Guice, the project's own storage layer
    BASE           35555d03ec   the commit before the change (Support GV500CNA binary format)
    HEAD           f212f83a36   the change, squash commit of PR 5931
    merged         27 Jun 2026
    pull request   5931 "Make memory storage concurrent-safe"
    known bug      the one the PR fixes: MemoryStorage is built on HashMap and HashSet and is read
                   by API and protocol threads at the same time as it is written
    outcome        HEAD is the fix, the defect is on BASE. The protocol found it blind at stage 5:
                   a probe with four writers adding devices and permissions while four readers
                   list them fails on BASE with ConcurrentModificationException out of
                   MemoryStorage.getObjects, and passes on HEAD. A second probe, an update of an id
                   that is not stored, fails on BASE with a NullPointerException from
                   MemoryStorage.updateObject and passes on HEAD. Both are known-bug controls,
                   reported and not counted as novel.

Provenance: this case was run on 21 Sep 2026 in the sandbox that ran the other traccar cases, from
the queue in the appmap-rules taxonomy (traccar 5931, 5801, 5861). It was not rerun on a clean
machine and has no control run without the AppMap agent attached. The recording setup is the one
shared by every traccar case in this repository.

The protocol in [../PROTOCOL.md](../../PROTOCOL.md) was run as the reviewer of the merged pull
request. The review is in [REVIEW.md](REVIEW.md).

## What the application does

With `database.memory` set, traccar runs without a database: `MainModule` binds `Storage` to
`MemoryStorage`, a map of class to id to object plus a map of permission pairs. Every part of the
server goes through it, on its own threads: Jetty threads serving `GET /api/devices` and
`POST /api/devices`, Netty threads decoding device messages and updating positions, the scheduled
tasks. `getObjects` streams the values of one of those maps and filters them; `addObject` puts into
the same map; `addPermission` adds to a set the permission condition iterates.

## What the change did

One file, `MemoryStorage.java`. `HashMap` becomes `ConcurrentHashMap` for the outer and inner maps,
the permission sets become `ConcurrentHashMap.newKeySet()`, and `updateObject` stops wrapping a
possibly-null lookup in `List.of(...)`: an id that is not stored now updates nothing instead of
throwing.

## Stage 0: the prerequisites

On the BASE worktree, `./gradlew test` (whole suite, no agent), Temurin 25.0.4.1, Gradle 9.3.1:
600 tests completed, 28 skipped, and the only failures are the two stage 5 probe tests that fail by
design on BASE. Every project test passes. The change is in a storage implementation that exists
so that the server needs no database, so no database and no container were needed; the probe
constructs `MemoryStorage` and calls its public interface the way `DeviceResource` and the
position pipeline do. No mocks anywhere.

## Stages 1 to 4

The recording setup from the earlier traccar cases, cherry-picked onto both revisions, with the
manifest adapted to the tests present here: 24 of the project's own tests, one to three per
subsystem. Stage 2 on BASE: "seeded 24". Stage 3 on HEAD: "seeded 24". Stage 4: `compare` 0
changed of 24. Then the diff was read and `covers` run:

    No baseline runs a code object matching 'MemoryStorage'

The storage layer has no tests on either revision, and the memory implementation is never
constructed by any project test. The behaviors written down before adding anything:

1. Readers listing objects, with and without a permission condition, while writers add objects
   and permissions on other threads, must not fail and must see every object once the writers
   are done.
2. Updating an object by an id that is not stored must change nothing and not fail.

## Stage 5: the probe, on both branches

`MemoryStorageConcurrencyProbeTest`, two JUnit 5 tests in `src/test/java/org/traccar/storage`,
identical on both branches.

- `listingDevicesWhileOtherThreadsAddThemDoesNotFail`: one user, four writer threads each adding
  500 devices and a user-to-device permission for each, four reader threads calling `getObjects`
  with the permission condition and with none until the writers are done. Asserts no thread
  failed and 2,000 devices are listed afterwards.
- `updatingAnObjectThatIsNotThereChangesNothing`: one stored device, `updateObject` with an id
  that does not exist, then the stored device is read back unchanged.

| Probe | BASE | HEAD |
| --- | --- | --- |
| listing while other threads add | **fail**, ConcurrentModificationException in readers | pass |
| update of an id that is not stored | **fail**, NullPointerException | pass |

Recorded with `manage.mjs update --record`, 26 entries on each branch. `covers` afterwards: 2 of
26 run `MemoryStorage#getObjectsStream`, 1 of 26 runs `MemoryStorage#updateObject`, 1 of 26 runs
`MemoryStorage#addPermission`.

Two recording adjustments, both in `appmap.yml`: `ReflectionCache.getProperties` and
`Permission.getKey` are called for every object and permission on every read and made the
concurrency trace 9 to 24 MB; excluding them brings it to 2.4 MB (BASE) and 2.6 MB (HEAD) with
every `MemoryStorage` call kept. The writer count was also cut from 5,000 objects per writer to 500
once the failure was reproducing every run.

## Stage 6: what was found, and by which stage

- **Stage 2 alone flagged nothing**: 0 of 24 changed, and `covers` said why.
- **Stage 5 found both defects on BASE.** The concurrency recording on BASE has four
  `MemoryStorage#getObjects` calls, one per reader thread, each raising
  `java.util.ConcurrentModificationException` from `HashMap.java:1793` inside the stream over the
  device map's values, and the test method raising the assertion. On HEAD the same readers return
  lists and the method returns. The update recording on BASE has `MemoryStorage#updateObject`
  raising `java.lang.NullPointerException` from `Objects.java:220` (`List.of(null)`); on HEAD it
  returns, the following `getObjects` runs, and one device with its name intact is listed.
- **What a user saw on BASE.** In memory mode, a `GET /api/devices` served while a device is being
  added (by the API, by a protocol decoder registering an unknown device, or by any scheduled
  write) fails with a 500 from the uncaught exception, and the same for any listing endpoint. The
  update path throws when a `PUT` names an id that no longer exists, where the database
  implementation updates zero rows. Both are confined to `database.memory`, which the project
  offers for evaluation and small installs without a database.
- **The result: known-bug control, defect on BASE, fixed by HEAD.** Every recorded difference is
  one the description names. Nothing changed in the 24 project traces.

## Tooling notes

- The plugin, `-Pappmap` and Gradle 9 notes from the earlier traccar cases apply unchanged.
- A trace of a concurrency test has one event block per thread, and the agent writes the blocks in
  an order that varies between runs, so the engine's two-run stability check reports the
  concurrency trace as unstable. It was read for its exceptions and call counts, not compared
  node by node.
- Per-object helpers that are called inside a tight loop (`ReflectionCache.getProperties`,
  `Permission.getKey`) dominate a recording's size. Exclude them in `appmap.yml`; the calls that
  matter are the storage methods that contain them.

## Where the tests live and what they run against

JUnit 5 tests in the repository, the project's Gradle build, the real `MemoryStorage` and the
real `Request`, `Condition` and `Permission` classes. No database, no server, no mocks. The
probe does not go through HTTP; the API resources call the same `Storage` methods with the same
`Request` shapes.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first
    files/base/        every file the setup added on top of BASE: build.gradle, appmap.yml,
                       .gitignore, .gitattributes, the manifest, the sanitized baselines, the probe
    files/head/        the same on top of HEAD, with the baselines re-recorded there
    reproduce.sh       rebuilds both branches in ./repo and runs the comparison

Nothing here is sent to the upstream project.

## Reproduce the review

    ./reproduce.sh              rebuild the branches and compare the committed gold traces
    RECORD=1 ./reproduce.sh     also re-record every gold trace on both branches, bless, compare

Needs git, Node, the AppMap CLI, the getappmap/skills checkout (cloned by the script if absent),
and for re-recording a JDK 21 or newer in JAVA_HOME. No database and no container are needed.

## The commits the setup made

On `pr5931-base` (35555d03ec):

    fb9f2febe appmap: instrumentation and the manifest on the 5936 base revision  (cherry-picked)
    0822acd17 appmap: baseline gold traces on the 5931 base revision
    846d2a055 appmap: focused probe for the changed symbols, added to the gold traces
    21a679be0 appmap: exclude the reflection cache and permission key from the recordings, rebless

On `pr5931-head` (f212f83a36):

    2fe9bcc3b appmap: instrumentation and the manifest on the 5936 base revision  (cherry-picked)
    cb686d023 appmap: baseline gold traces on the 5931 head revision
    626130fec appmap: focused probe for the changed symbols, added to the gold traces
    95c6a7110 appmap: exclude the reflection cache and permission key from the recordings, rebless

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
