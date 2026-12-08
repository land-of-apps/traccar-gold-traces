# traccar: in memory mode, only the latest position of each device is kept

<!-- cover:start -->
## At a glance

Traccar can run without a database (memory mode). PR 5936 made that mode keep only each device's latest position, which is its intent, but three API behaviours still offered there break: position history comes back short, fetching a position by an id the server itself issued fails with a null pointer (400), and a late report is silently dropped. **Resiliency, web requests, data loss.** Novel, medium. Database mode is unaffected.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before** (BASE `9aea33b841`): the position is found by its id and returned. 200.

![sequence-base](diagrams/sequence-base.png)

**After** (HEAD `f8f043d983`, PR 5936): the store dropped that position; `getJson` hits a null and the API answers 400.

![sequence-head](diagrams/sequence-head.png)

## Reproduce it

```sh
./reproduce.sh            # rebuild both commits and compare the committed recordings
RECORD=1 ./reproduce.sh   # also re-run the tests and re-record
```

Full requirements and steps: [Reproduce the review](#reproduce-the-review).

---
<!-- cover:end -->

track          novel, latent on BASE and unchanged by HEAD (history endpoints fail in memory mode); blind review of a feature PR
    upstream       traccar/traccar
    what it is     GPS tracking server: device protocol decoders, a REST API for users, devices,
                   groups and positions, a permissions model deciding who sees which devices
    stack          Java 21, Gradle 9.5, Jersey (JAX-RS) on Jetty 12, Guice, the project's own
                   storage layer, either JDBC over a database or an in-memory store
    BASE           9aea33b841   the commit before the change
    HEAD           f8f043d983   the change (squash commit of pull request 5936)
    merged         3 Jul 2026
    pull request   5936 "Limit MemoryStorage to latest position per device"
    known bug      none reported

Provenance: this case was produced in the goldtrace-foresight trials (16 to 20 Sep 2026) and copied
here unchanged. Unlike the fineract and Stirling 7806 cases, it has not been rerun on a clean machine
and has no control run without the AppMap agent attached. The reproduce script is the one that was
used at the time; treat its expected output as recorded, not re-verified.

This is a foresight trial. The protocol in [../PROTOCOL.md](../PROTOCOL.md) was run as the reviewer
of a merged pull request with no reported defect. The review is in [REVIEW.md](REVIEW.md).

## What the application does

traccar can run without a database. Setting `database.memory` to true swaps the JDBC storage layer
for an in-memory store, and everything the server keeps, users, devices and the positions the
devices report, lives in memory for as long as the process runs. Operators use it for a throwaway
instance, a forwarder that only passes positions on to another system, or a container that should
carry no state on disk.

Everything else behaves the same way in that mode: the same REST API, the same permission checks,
the same position pipeline. The API can be asked for the position history of a device between two
times, for a particular position by the id the store gave it, and for the latest position of every
device the caller may see.

## What the change does

Before the change the in-memory store kept every position it was given, so memory grew for as long
as the server ran. The change makes the store hold at most one position per device: when a position
arrives it looks for an existing one from the same device, and if the one it holds is newer it
throws the arriving position away without storing it, otherwise it removes the old one and stores
the new one. Either way it hands the caller a fresh id.

## Stage 1: what was known

The pull request number, its title, and the two commits. The description and the diff were not read
until stage 4.

## Stage 2: the baseline, on BASE

The recording setup from the earlier traccar trial was carried over: the AppMap Gradle plugin
attached behind `-Pappmap`, the same `appmap.yml`, `org.traccar` recorded in full with labels on
authentication, authorization, the cache and the storage layer. The machine's JDK was 17, and the
build compiles for 21, so a Temurin 21 was installed for the recording.

The baseline is 24 recordings, all from tests the project already had: the protocol decoders, the
position pipeline handlers, the event handlers, trip and stop detection, geofences, the calendar,
the address formatter, the position forwarder, the config, the query builder against H2 and the
cache manager. No test was added for the baseline.

## Stage 3: the change applied

The same recording setup and the same 24 entries on HEAD. Both revisions recorded clean and stable
across two runs.

## Stage 4: the drift and the coverage, before adding anything

The comparison of the two baselines: 0 traces changed of 24, no SQL difference, no API difference,
no scanner finding. Then the coverage question: not one of the 24 recordings contains the in-memory
store at all. The project has 602 tests and none of them runs the server in memory mode, so the
silence of the baseline says nothing about this change.

Reading the diff and the code around it, the behaviours the change touches and nothing covered:

1. The position history of one device over a time range, which the reports screen reads.
2. Asking for a position by the id the store handed back when it accepted it.
3. A report that reaches the server late, carrying an older fix time than the one already held.
4. The latest position of every device, the live map view. This is the behaviour the change is
   meant to preserve, so it is the control.

## Stage 5: going deep on those behaviours, on both revisions

Four tests were added, `MemoryModePositionHistoryTest`, with a small helper that starts the
project's real web server (Jetty, Jersey, the Guice injector built the way `Main` builds it) with
`database.memory` turned on, so the store under test is the real one and the reads go through the
real API. The same test source was recorded on both revisions.

Two things had to be worked around in the harness, neither of them caused by the change:

- **Password login does not work in memory mode, on either revision.** The login service looks a
  user up with the condition `LOWER(email) = ...`. The in-memory store resolves a condition by
  calling the matching Java getter on the object, there is no getter called `LOWER(email)`, and it
  fails with a null pointer error before any password is checked. This is still the case on the
  project's main branch today. The tests therefore authenticate with an API token, which is a real
  production path and goes through the same security filter.
- The tests write positions through the store directly, the way the position pipeline writes them,
  and then read them back through the API.

All four pass on BASE. Three fail on HEAD.

## Stage 6: what was found, and by which stage

- **The stage 2 baseline alone flagged nothing**, and the coverage question at stage 4 said why.
  Not one of the 24 recordings contains the in-memory store, because none of the project's 602
  tests starts the server in memory mode. Everything below came from the stage 5 tests.
- **The change does what it says.** In memory mode the store now keeps the latest position of
  each device, and the control behaviour, the latest position of every device, is identical on
  both revisions.
- **Three behaviours the REST API still offers stop working in that mode.** A device's history
  over a time range returns one position on HEAD where BASE returns the three the device
  reported. A position fetched by the id the store returned answers 400 with a null pointer error
  recorded inside the request, where BASE answers 200 with the position. A report that arrives
  late is discarded while the caller is still handed a fresh id, and nothing tells the caller.
- **What was ruled out.** Database mode is untouched, the 24 baseline recordings are identical on
  both revisions, and no authentication or authorization behaviour changes. The failing fetch
  stops before the permission check, so nothing is disclosed.
- **Existing defect found on the way, not scored against this change.** Password login cannot
  work in memory mode on either revision, because the store cannot resolve the `LOWER(email)`
  condition the login service uses. It is still on main today.
- **The outcome is `finding`, medium severity.** Medium because a supported mode silently loses
  stored data and answers an error to an id the server itself issued, while the mode is optional
  and the default database deployment is unaffected.

What upstream should be told: memory mode should say what it supports, since history over a range now answers short and a position identifier the server itself issued fails with a null pointer rather than an empty result, and password login cannot work in that mode at all.

## What is in this folder

    files/base, files/head   the recording config, the manifest, the added test and the 28 gold
                             traces as they were recorded on each revision
    REVIEW.md                the review written from the comparison
    reproduce.sh             rebuilds both branches from upstream and re-runs the comparison

## Reproduce the review

    ./reproduce.sh            rebuild the branches and compare the committed traces
    RECORD=1 ./reproduce.sh   also re-run the tests and re-record

Needs a JDK 21 or newer on `JAVA_HOME` and network access for the Gradle build.
