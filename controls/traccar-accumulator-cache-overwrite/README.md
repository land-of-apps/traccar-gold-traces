# traccar: Accumulator reset stored with the current server time so the cache takes it

<!-- cover:start -->
## At a glance

Resetting a device's accumulators (odometer, engine hours) writes a new position, but on databases that truncate the stored server time, the cache refused it as older than the one it held. The next report kept counting from the old distance. The PR made the cache accept the reset. **Data integrity, caching, SQL, web requests.** Control: found blind on BASE; HEAD is the fix.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before the fix** (BASE): the cache's `updatePosition` returns at once and keeps the old position.

![sequence-base](diagrams/sequence-base.png)

**After the fix** (HEAD): the cache takes the reset copy and prunes the older positions.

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
                   groups and positions, a permissions model deciding who sees which devices
    stack          Java 21, Gradle 9.5, Jersey 4 (JAX-RS) on Jetty 12 (ee10), Guice, the project's
                   own JDBC storage layer over H2 by default (MySQL, MariaDB, PostgreSQL and SQL
                   Server optional), Netty for the device protocols
    BASE           b0cef79bc7   the commit before the change
    HEAD           2710d25d83   the change (squash commit of PR 5948)
    merged         15 Jul 2026
    pull request   5948 "Fix accumulators getting overwritten bug due to caching"
    known bug      none

Provenance: this case was produced in the goldtrace-foresight trials (16 to 20 Sep 2026) and copied
here unchanged. Unlike the fineract and Stirling 7806 cases, it has not been rerun on a clean machine
and has no control run without the AppMap agent attached. The reproduce script is the one that was
used at the time; treat its expected output as recorded, not re-verified.

This is a foresight trial. The protocol in [../PROTOCOL.md](../../PROTOCOL.md) was run as the
reviewer of a merged pull request with no reported defect, and the case says what it found. The
review is in [REVIEW.md](REVIEW.md). Each stage is recorded below as it happened, with what was
known at the time.

## What the application does

traccar receives location reports from GPS devices, runs each position through a pipeline of
handlers (filtering, distance, events) and stores it. Two running totals travel with every position:
the total distance and the engine hours, called accumulators. The distance handler computes the next
total from the previous position, which it reads from an in-memory cache the server keeps for every
connected device. A user with rights to a device can reset the accumulators through the API, for
example after fitting the tracker to a new vehicle.

## What the change did

The reset endpoint copies the device's latest position, writes the new totals into the copy, stores
it as a new position row, points the device at that row, and pushes the copy into the cache. The
change stamps the copy with the current server time before storing it. The cache accepts a position
for a device it holds only if it is not older than the one it has, comparing fix times first and
server times when the fix times are equal, as they are for the copy.

## Stage 1: what was known

The pull request number, its title, and the two commits. Nothing else from the description or the
diff was read until stage 4, and the description itself was read at stage 6.

## Stage 2: the baseline, built with the gold trace skill on BASE

The setup from the first traccar trial (October 2025 revision) was cherry-picked onto this BASE,
nine months later: the config commit conflicted on the plugin block's version lines and was resolved
keeping this revision's versions. Then the baseline was built here.

- **Toolchain.** The build compiles for Java 21 and has no toolchain block. JDK 20 on this machine
  cannot compile for 21, so Gradle 9.5.1 was launched with JAVA_HOME pointing at the Temurin 25 that
  Gradle's own JDK cache already held from an earlier case. No Docker or Podman.
- **Build and tests as-is.** `./gradlew test`: 424 test classes, 597 tests, 0 failures, 27 skipped,
  three minutes. This revision has, beyond the decoder and handler tests of the older one, a query
  builder test against H2, a cache manager test over a mocked storage, a map matcher test, the
  newer motion processor's tests, and attribute map tests.
- **Recording.** As in the first trial: plugin 1.2.0, agent 1.30.1, attached to the test task behind
  `-Pappmap`, `-PappmapIgnoreTestFailures` for failing assertions. `appmap.yml` and its labels are
  the same. One more class is excluded on this revision: the attribute map (`model.AttributeMap`),
  which replaced a plain map and ran thousands of times per decoder test (one decoder trace was 2.9 MB
  against 36 KB on the older revision), and `BaseProtocol.nameFromClass`, a class scan that ran 266
  times in the position forwarder test.
- **Recording depth.** As in the first trial, decided from the stack: `org.traccar` in full, the
  security filter and login `security.authentication`, the permissions service
  `security.authorization`, the session resource and helper, the cache manager `cache.read`,
  `cache.update`, `cache.invalidate`, the storage layer in full with its JDBC SQL captured.
- **Coverage, from the project's own tests.** The census of the whole suite, 551 recordings: no
  recording runs `PermissionsService`, `SecurityRequestFilter`, `LoginService`, `SessionResource`,
  `DatabaseStorage`, `ConnectionManager` or `DeviceResource`. `QueryBuilder` is run by the three
  query builder tests against H2, with SQL. `CacheManager` is run by the cache manager test. The
  nineteen entries of the first trial were kept (one test class renamed on this revision) and five
  added, all through `discover`, all stable under `check --record`. Twenty-four entries:

      storage             query builder on H2: typed round trip, setObject write and read, batch insert
                          (the only baseline traces with SQL)
      cache               cache manager: a device added, a position stored twice with the same fix
                          time, the later one kept (cache.update, cache.read)
      events              the newer trip logic's motion detection, plus the four event handlers
      protocol decoding, position pipeline, reports, geofence, calendar, geocoder, forwarding, config
                          as in the first trial

  The API resources with their permission checks and the storage layer as the application uses it
  have no test on this revision to record. The cache manager's test is the one baseline trace in
  this change's neighbourhood, and it drives the branch where a position with the same fix time
  replaces the cached one.

## Stage 3: the change applied

`appmap-head` at 2710d25d83, the four setup commits cherry-picked with no conflicts. The same 24
entries re-recorded: `check --record` found all stable, `update --dry-run` reported "unchanged 24".

## Stage 4: the drift and the coverage, before adding anything

`appmap-review compare` of the two baselines: 0 changed of 24, no SQL difference, no API
difference. The baseline alone flagged nothing.

The diff was then read. One file, `DeviceResource.java`, two lines: an import and
`position.setServerTime(new Date())` in `updateAccumulators`, before the copied position is stored.
`covers` on the committed baseline: `DeviceResource`, `PermissionsService`, `DatabaseStorage`,
`ConnectionManager` miss. `CacheManager` hit, by the cache manager test.

Reading the endpoint and the cache for the coverage matrix: the copy has the fix time of the
original, so in `CacheManager.appendPosition` the server time decides whether the cache takes it.
On BASE the copy carries the server time read back from the database row. H2, the project's
default, stores TIMESTAMP with microsecond precision, so the row comes back with the same server
time the position was stored with. A database that truncates the column to whole seconds, which is
MySQL's default for TIMESTAMP, returns an earlier time.

Behaviors the change touches that no unit or integration test covered on either branch, written
down before anything was added:

1. The reset over the API against the database: a new position row with the reset totals, the
   device's positionId moved to it, the original row kept, the action logged.
2. The cache beside it, while the device is held in the cache as a connected device is: whether the
   cache's latest position after the reset is the reset copy or the old one, and therefore which
   total the next position continues from, in the distance handler.
3. The same with a stored server time earlier than the cached one, the state a whole-second
   TIMESTAMP column leaves behind. This is the branch the change reaches for.
4. The negative branches: a user without permission to the device is refused, a device with no
   position is refused.

No new package is needed at stage 5: the cache manager and the storage layer are already recorded.

## Stage 5: going deep on those behaviors, on both branches

- **Five tests added**, `DeviceAccumulatorsTest`, with a small `ApiTestServer` helper that starts
  the project's real `WebServer` (Jetty, Jersey, the Guice injector built the way `Main` builds it,
  H2 in memory with the project's own Liquibase schema) on a free port. First on HEAD, then
  cherry-picked onto BASE with no conflicts. Each test gets its own device, created through the API
  and held in the cache before the test body starts, the way a connected device is held while it
  reports. All five pass on HEAD.
  - The reset stores a new position row with total distance 0 and hours 0 and the original fix
    time, moves the device to it, keeps the original row (both branches).
  - With the device held in the cache and the stored row carrying the same server time as the
    cached position (what H2 returns): after the reset the cache holds the reset position and the
    next position through the distance handler continues from 0 (both branches).
  - With the stored row's server time truncated to the second and the cached position carrying the
    milliseconds (what a whole-second TIMESTAMP column returns): after the reset the cache must hold
    the reset position (fails on BASE: the cache keeps the old position with total distance 1000 and
    the next position continues from it).
  - A second, non-administrator user without permission to the device is refused and nothing is
    stored (both).
  - A device that never reported a position: refused (both).
- **Recorded on both sides.** `discover` reported every one as adding coverage no existing entry
  had: `DeviceResource.updateAccumulators`, the permission checks with their `security.authorization`
  label, the SQL against `tc_positions`, `tc_devices`, `tc_actions` and the permission tables, the
  cache labels, and the HTTP routes.
- **Determinism.** The first version of these tests created the device and placed it in the cache
  inside the test body. `check --record` found three of them unstable: when a device enters the
  cache, `CacheManager.initializeCache` iterates a `Set.of` of linked classes, and a `Set.of` in Java
  iterates in an order that changes from one JVM run to the next, so the order of the permission
  queries changed between the two recordings. The device creation and the cache hold were moved to
  `@BeforeEach`, which the agent does not record, and every test was stable afterwards. The log
  formatter exclusion and the `-Pappmap` check of the first trial were applied here too.

- **A third, in the application, could not be fixed here.** The storage layer builds the column
  list of every INSERT from `ReflectionCache.getProperties`, a `HashMap` filled from
  `Class.getMethods()`, whose order is not the same in every JVM run. So the SQL text of an INSERT
  into `tc_positions`, `tc_devices`, `tc_users` or `tc_actions`, and the order of the query builder's per-column setter calls,
  can differ between two recordings of the same test, and the engine's two-run check then reports
  the trace as nondeterministic. The variation was confirmed by recording one test twice by hand
  and diffing the call sequences: only the column order differed. Every trace that writes a row
  is exposed to it. The review below treats a changed INSERT column order as noise and checks each
  changed trace for structural differences beyond it.

## Stage 6: what was found, and by which stage

- **The stage 2 baseline alone flagged nothing.** Zero traces changed. The project's own tests
  never reach the reset endpoint, and the cache manager's test drives the branch where the fix
  times are equal and the server times equal, which behaves the same on both revisions. The
  coverage matrix at stage 4 said so before any test was added.
- **The stage 5 tests showed the change and nothing else.** Of the five new traces, one differs in
  structure between the revisions: with a stored server time earlier than the cached one, the cache
  refuses the reset copy on BASE (`updatePosition` returns at once) and takes it on HEAD (it reads
  the trip-logic setting, looks the device up in the cache, prunes the older positions). On BASE the
  test's next position continues from the old 1000 m, on HEAD from 0. Two more traces differ only in
  the INSERT column order and the setter order that vary between JVM runs, and one only in the order
  in which the agent wrote three Jetty threads' events. After normalising those, their call
  sequences are identical on both revisions. The remaining new trace and the 24 baseline traces are
  unchanged.
- **The description, read now.** It says the fix "makes sure that cache always picks the updated
  position as latest position" and points at two closed issues. The recordings confirm exactly that
  and show no other change. On the project's default database the old behavior does not appear on
  its own: H2 returns the stored row with the same server time the position was stored with, so on
  BASE the copy is taken anyway. The bug the change fixes belongs to a database that truncates the
  server time, and the third test reproduces that state.
- **The result: null.** The change does what it says and the recordings show nothing else changed.
  The review in [REVIEW.md](REVIEW.md) has no finding. Two facts about the application, not the
  change, were found on the way and are recorded in the setup notes: the storage layer's INSERT
  column order varies between JVM runs, and the cache loads a device's linked objects in an order
  that varies between runs. Neither is a defect. Both make recordings of this application harder
  to compare.

## Tooling notes

- The same plugin and property notes as the first traccar trial apply.
- The agent records only methods annotated `@Test`. Setup that is nondeterministic by nature (here
  the cache loading a device's linked objects in `Set.of` order) can be kept out of a gold trace by
  moving it to `@BeforeEach` or `@BeforeAll`.
- This trial's clone was a linked git worktree of the first trial's clone. The agent logs "Current
  git repository is an unsupported configuration" in a worktree and writes no `metadata.git` block,
  so these baselines carry no branch or commit in their metadata. The compare does not use it.
- When a test's requests are served by different Jetty threads, the agent writes each thread's
  events as a block and the order of the blocks varies between runs, so the same three requests
  can appear in a different order in two recordings of one test. The digest sees that as a change.
- The stage 5 traces are 170 KB to 460 KB sanitized, under the engine's warning threshold, most of
  it the query builder's per-column setters. They were left as they are.

## Where the tests live and what they run against

- All tests are JUnit tests in the repository and run under the project's own Gradle build on both
  branches.
- The database is H2 in memory through the project's own `DatabaseStorage` and Liquibase changelog.
  H2 is the project's default engine, not a stand-in. What it cannot show is the state a MySQL or
  MariaDB server leaves behind on its own: a server time truncated to the second on the stored row.
  The third test writes that state explicitly and says so in its comment. A run against MySQL in a
  container would show the truncation happening in the database rather than in the test.
- Remote services: none are reached. The project has no contract test against them.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first, with setup notes at the end
    files/base/        every file the setup added or changed on top of BASE: build.gradle, appmap.yml,
                       .gitignore, .gitattributes, the manifest, the sanitized baselines, the stage 5
                       test class and its server helper
    files/head/        the same on top of HEAD, with the stage 5 baselines re-recorded there
    reproduce.sh       rebuilds both branches in ./repo and runs the comparison

Nothing here is sent to the upstream project.

## Reproduce the review

Needs git, Node, the AppMap CLI at `~/.appmap/bin/appmap` (3.201 or newer) or `appmap` on PATH,
and the skills from getappmap/skills (the script clones them next to this folder if absent).

    ./reproduce.sh              rebuild the branches and compare the committed gold traces
    RECORD=1 ./reproduce.sh     also re-record every gold trace on both branches, bless, compare

Re-recording needs JAVA_HOME pointing at a JDK 21 or newer, network access for Gradle to download
the dependencies, and about ten minutes per branch. No database is needed. The tests use H2 in
memory.

## The commits the setup made

On `appmap-base`:

    142fcbef7 config: AppMap recording of the tests via the Gradle plugin, attached behind -Pappmap
    5add5a959 exclusions: leave decoder byte helpers, the attribute map, model plumbing and test scaffolding out of the recordings
    ed1c41717 commands: gold-traces manifest with the Gradle record command
    d6bafb7ba chore(gold-traces): establish baseline
    f5b8760a2 stage 5: accumulator reset over the API and the cache beside it, on both branches   (cherry-picked from appmap-head)
    81235b7e3 chore(gold-traces): baseline for the accumulator coverage
    4768356ed stage 5: create and hold the device in the cache before each test body   (cherry-picked)
    be483adc5 config: attach the agent only for a command-line -Pappmap   (cherry-picked)
    4274e6455 exclusions: leave the log formatter out of the recordings   (cherry-picked)
    3ef56d365 commands: leave the JDK to the environment   (cherry-picked)
    a9dd26af9 chore(gold-traces): re-bless after the stable test setup and the log formatter exclusion

On `appmap-head`, the first four cherry-picked (caaa5bf97, 911be415d, 9fb57ccf7, 1085f8695), then:

    403ee8233 stage 5: accumulator reset over the API and the cache beside it, on both branches
    84236d114 chore(gold-traces): gold update for the accumulator change
    05ff04be6 stage 5: create and hold the device in the cache before each test body, so the recordings are stable
    49f2849b7 config: attach the agent only for a command-line -Pappmap
    ca1d33e07 exclusions: leave the log formatter out of the recordings
    ff7eb7a70 commands: leave the JDK to the environment
    35264d21d chore(gold-traces): re-bless after the stable test setup and the log formatter exclusion

The first three setup commits came from the first traccar trial by cherry-pick, with one conflict
in the plugin block resolved for this revision's versions.

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
