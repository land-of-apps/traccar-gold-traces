# AppMap Behavioral Review: Accumulator reset stored with the current server time so the cache takes it

**Revisions:** `appmap-head` (2710d25d83) vs `appmap-base` (b0cef79bc7) · **Date:** 2026-09-17 ·
**Commits:** `2710d25d83` Fix accumulators getting overwritten bug due to caching (PR 5948)

> ⚠️ **How this review works.** Twenty-nine of the project's JUnit tests were recorded on both
> revisions with the AppMap Java agent (a gold trace: the HTTP request, the permission checks it
> passes, the application code it reaches, the SQL it runs, the cache calls it makes). Twenty-four
> come from the project's own suite, one per subsystem. Five were added at stage 5 of the protocol,
> after the first comparison showed that no project test runs the API. The two sets were compared.
> Timing and data values are excluded, so a reported change is a difference in what ran, with one
> caveat stated once: the storage layer builds the column list of every INSERT in an order that
> varies between JVM runs, so the SQL text of an INSERT and the order of the per-column setter
> calls can differ between two recordings of the same test. Each changed trace below was checked
> for differences beyond that. The database is H2 in memory, the project's default engine. The
> tests added at stage 5 assert the head revision's stated behavior, so on the base revision one of
> them fails by design and its recording shows the old behavior.

## What the change does

Every position a device reports carries two running totals, the total distance and the engine
hours. A person with rights to a device can reset them through the API, for example after moving
the tracker to another vehicle. The server does that by copying the device's latest position,
writing the new totals into the copy, storing the copy as a new position row, and handing it to the
in-memory cache the position pipeline reads for a connected device. The cache keeps only positions
that are not older than the one it holds, comparing fix times first and server times when the fix
times are equal, as they are for the copy. The change stamps the copy with the current server time
before it is stored, so the cache always takes it. Before the change the copy kept the server time
read back from the database row. Everything else about the reset is unchanged.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 0 | none |
| 🟢 Low | 0 | none |

Not merge blocking. The change does what it says and the recordings show nothing else changed. The
one trace that differs in structure between the revisions is the one that drives the branch the
change reaches for, and the difference is the cache taking the reset position on the head revision
and refusing it on the base revision.

## Findings

None.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behavior compared | ⚠️ 4 changed, 0 new, 0 removed of 29 | all four are stage 5 traces of the reset endpoint. One differs in structure (the cache branch, intended). Three differ only in the INSERT column order and the order of per-column setter calls, the storage layer's run-to-run variation. After normalising those, their call sequences are identical on both revisions, 173 calls to 173 in the largest |
| Behavior changed in code the PR did not touch | ✅ none | the structural difference is inside `CacheManager.updatePosition`, called from the changed method with the changed position |
| Places that should have the check but do not | ✅ | the permission checks (`checkPermission`, `checkEdit`, both `security.authorization`) run on both revisions before anything is stored, and a user without rights is refused on both |
| Tests and recordings for the new behavior | ✅ after stage 5 · ❌ before it | no project test runs the reset endpoint or any API resource on either revision. The cache manager's own test drives the equal-fix-time branch over a mocked storage |
| Database queries | ✅ as described | the same statements on both revisions: the latest position read, the position insert, the device update, the action log insert. The compare reports one INSERT as new and one as removed. They are the same statement with its columns in a different order |
| HTTP responses | ✅ unchanged | 204 for the reset, 400 for the refused user and for a device with no position, on both revisions |
| Intended changes confirmed by a recording | ✅ | with a stored server time earlier than the cached one, the cache takes the reset copy on head and refuses it on base |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature List

1. **Stamp the reset copy with the current server time** before storing it, in `DeviceResource.updateAccumulators`, so the cache's ordering rule accepts it as the latest position.

### Coverage Matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| The cache takes the reset copy when the stored row's server time is earlier than the cached one | `DeviceAccumulatorsTest.testResetReplacesCachedPositionStoredWithTruncatedServerTime` (fails on base: the cache keeps the old totals and the next position continues from 1000 m) | ✅ added at stage 5, and it is the drift |
| The cache takes the reset copy when the stored row's server time equals the cached one (what H2 returns) | `DeviceAccumulatorsTest.testResetReplacesCachedPositionWhileDeviceIsHeld` | ✅ added at stage 5, same path on both revisions |
| The reset stores a new row, moves the device, keeps the original, logs the action | `DeviceAccumulatorsTest.testResetStoresNewPositionAndMovesDevice` | ✅ added at stage 5, same path on both revisions |
| A user without permission to the device is refused | `DeviceAccumulatorsTest.testResetRefusedWithoutDevicePermission` | ✅ added at stage 5, same calls on both revisions |
| A device with no position is refused | `DeviceAccumulatorsTest.testResetRefusedWhenDeviceHasNoPosition` | ✅ added at stage 5, unchanged |
| Everything else the application does | 24 baseline traces | ✅ unchanged |

Before stage 5 every row but the last was ❌ except the cache manager, which the project's
`CacheManagerTest` runs over a mocked storage: `covers` found no baseline running `DeviceResource`,
`PermissionsService`, `DatabaseStorage` or `ConnectionManager`.

### Suggested Labels

None needed. The stage 2 configuration labels the permission checks `security.authorization` and
the cache manager's `addDevice`, `updatePosition` and `removeDevice` `cache.update` and its reads
`cache.read`. All appear in the changed traces.

### Behavioral Drift

Four traces changed, all added at stage 5, none from the baseline.

    PUT /api/devices/{id}/accumulators, device held in the cache, stored row's server time one
    second earlier than the cached position's (testResetReplacesCachedPositionStoredWithTruncatedServerTime)

    both:  SecurityRequestFilter.filter (security.authentication)
             -> DeviceResource.updateAccumulators
                  -> PermissionsService.checkPermission, checkEdit (security.authorization)
                  -> SELECT latest position, INSERT INTO tc_positions, UPDATE tc_devices
                  -> CacheManager.addDevice (cache.update)
                  -> CacheManager.updatePosition (cache.update)
    base:                the copy is older by server time: refused, nothing else runs
    head:                the copy is taken: the trip-logic config is read, the device is looked
                         up in the cache (cache.read), the older positions are pruned
    both:             -> CacheManager.removeDevice (cache.update) -> 204

    On base the cache still holds the position from before the reset, and the test's next position
    through DistanceHandler continues from 1000 m. On head it continues from 0.

    the same request with equal server times (testResetReplacesCachedPositionWhileDeviceIsHeld),
    and the plain reset (testResetStoresNewPositionAndMovesDevice): the copy is taken on both
    revisions. The only differences are the INSERT column order and the setter order.

    the refused user (testResetRefusedWithoutDevicePermission): 173 calls on each revision, the
    same set, recorded with the three requests in a different order in the file (see setup notes).

The twenty-four baseline traces, which cover the protocol decoders, the position pipeline, the
event handlers, reports, geofences, calendars, the geocoder, forwarding, configuration, the query
builder on H2 and the cache manager, are unchanged in digest between the two revisions.

</details>

<details>
<summary><b>Setup notes</b></summary>

**Recorder.** AppMap Java agent 1.30.1, resolved by the com.appland.appmap Gradle plugin 1.2.0,
JUnit recordings, one per test. The plugin's own `appmap` task is skipped by Gradle 9.5.1 as
NO-SOURCE, so the agent is attached to the test task behind `-Pappmap`, checked against Gradle's
command-line properties. Record command: `./gradlew test -Pappmap -PappmapIgnoreTestFailures=true
--console=plain --tests <Class.method>...`, built by the engine from `framework: gradle`. JAVA_HOME
was Temurin 25.

**appmap.yml.** `org.traccar` in full, with the decoder byte helpers, the attribute map, the model
plumbing, the test scaffolding and the log formatter excluded. The security filter and login
service labeled `security.authentication`, the permissions service `security.authorization`, the
session resource and helper, the cache manager `cache.read`, `cache.update`, `cache.invalidate`.

**Deviation: JDK.** The build compiles for Java 21 with no toolchain block. Temurin 25 launched
Gradle and ran the tests.

**Deviation: database.** H2 in memory through the project's own storage layer and Liquibase
schema, the project's default engine. H2 keeps the milliseconds of a TIMESTAMP, so the state the
change reaches for, a stored server time earlier than the cached one, does not arise on its own
here. The third test writes that state and says so.

**Determinism, three sources.** (1) When a device enters the cache, `CacheManager.initializeCache`
iterates a `Set.of`, whose order changes between JVM runs, so the order of the permission queries
changed between recordings. The device creation and the cache hold were moved to `@BeforeEach`,
which the agent does not record. (2) The storage layer's INSERT column order and setter order vary
between JVM runs (`ReflectionCache.getProperties` fills a `HashMap` from `Class.getMethods()`). Not
fixable in a test. Every trace that writes a row is exposed, and the engine's two-run check reports
those traces as nondeterministic. (3) When a test's requests are served by different Jetty threads,
the agent writes each thread's events as a block and the order of the blocks varies between runs,
so the sequence diagram lists the requests in a different order. The refused-user trace has three
requests on three threads and shows this. Not fixable in a test.

**Deviation: git metadata.** This trial's clone was a linked git worktree. The agent does not
collect git metadata in a worktree, so the baselines carry no branch or commit in their metadata.

**Invocation record.**

    node $SKILL/appmap-gold-traces/assets/manage.mjs check  --dir gold_traces --record
    node $SKILL/appmap-gold-traces/assets/manage.mjs update --dir gold_traces
    node $SKILL/appmap-review/assets/review.mjs compare --base appmap-base --head appmap-head --dir gold_traces
    Run in: the repository root of the traccar clone, on each branch in turn.

</details>

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
