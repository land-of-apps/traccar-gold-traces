# AppMap Behavioral Review: in memory mode only the latest position of each device is kept

**Revisions:** `appmap-head` (f8f043d983) vs `appmap-base` (9aea33b841) · **Date:** 2026-09-17 ·
**Commit:** `f8f043d983` Limit MemoryStorage to latest position per device (PR 5936, merged 3 Jul 2026)

> ⚠️ **How this review works.** Twenty-eight test runs were recorded on both revisions with the
> AppMap Java agent. A recording is the tree of calls a test made, the HTTP requests and
> responses it produced, the security decisions it reached and the SQL it ran. Twenty-four come
> from the project's own suite and make up the baseline. Four were added at stage 5 of the
> protocol, after the first comparison came back silent because not one baseline recording
> contains the in-memory store. Timing and data values are excluded from the comparison, so every
> difference below is a real difference in what ran. One caveat, stated once. Two observations at
> the end of the drift section are read from the source rather than seen in a recording, and are
> marked there.

## What the change does

Traccar can run without a database, keeping everything in memory. This change makes that mode
keep only the most recent position of each device, so the server's memory use stays bounded no
matter how long it runs or how often devices report.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 1 · three behaviours the REST API still advertises in memory mode stop working, and two of them fail with an error rather than an empty answer (#1) | say what memory mode supports, and make the history endpoints answer accordingly |
| 🟢 Low | 1 · password login has never worked in memory mode, on either revision and on main (#2) | fix separately |

Not a defect report against the merge. The change is deliberate, its stated goal is met, and the
live map view, the one behaviour it was protecting, holds. Medium because a supported mode
silently loses stored data and answers an error to an identifier the server itself issued, while
the mode is optional and the default database deployment is untouched.

## Findings

### 1 · 🟡 MEDIUM — history, fetch by id and late reports stop working in memory mode

**File:** [src/main/java/org/traccar/storage/MemoryStorage.java](src/main/java/org/traccar/storage/MemoryStorage.java) ·
**Evidence:** focused traces
`MemoryModePositionHistoryTest#theTrailOfWhereADeviceHasBeenIsStillThere`,
`#aPositionIdHandedBackByTheStoreCanStillBeFetched` and
`#aDelayedReportThatArrivesOutOfOrderIsKept`, all three failing on head

**Background.** Storing a position returns an identifier, and the rest of the position pipeline
carries that identifier around, including onto the device's own record. The REST API offers three
things built on stored positions: the trail of a device over a time range, a position fetched by
its identifier, and acceptance of a report that arrives out of order.

```
device reports 3 positions over half an hour
      |
      +-- base: all three kept
      |          history over the range -> 3 positions
      |          GET /api/positions by the returned id -> 200
      |
      +-- head: only the newest kept
                 history over the range -> 1 position          [silently short]
                 GET /api/positions by the returned id -> 400, null pointer inside the request
                 a late report -> discarded, and a fresh id handed back for it   [no error]
```

**What is right.** The bound itself works, and the latest position of every device, which is what
the live map reads, is identical on both revisions. The failure also leaks nothing: the endpoint
loads the position first and asks the permissions service afterwards, so with nothing stored the
request fails before any authorization decision is reached.

**What is off.** Three user-visible behaviours change and none is mentioned in the description.
A device's trail over a time range returns one position instead of three, and the reports screen
and the trips and stops reports read exactly this data. An identifier the server handed out stops
resolving, and the request fails with a null pointer error recorded inside the HTTP request and
answered to the caller as a 400, rather than as an empty result. A report whose fix time is older
than the one already held is discarded silently while the caller is still handed a fresh
identifier for it.

**Fix.** If memory mode is latest-position-only, say so and make the endpoints that read history
answer accordingly, with an empty result or an explicit refusal rather than a null pointer, and
do not hand back an identifier for a position that was not stored. Upstream has since
half-addressed the last of those: a later commit on main returns zero on the discard path and
allocates an identifier only when the position is actually stored, which removes the identifier
that looks valid but is not. It does not restore the history, and a device pointed at position
zero still resolves to nothing.

### 🟢 Low

- **2** · Password login cannot work in memory mode at all —
  [src/main/java/org/traccar/api/security/LoginService.java](src/main/java/org/traccar/api/security/LoginService.java)
  — the login service matches the address with a condition written as `LOWER(email)`, and the
  in-memory store resolves a condition by calling the Java getter of that name, which does not
  exist, so it fails with a null pointer error before any password is checked. It is on both
  revisions and on main today, so anyone running memory mode has to use an API token, which is
  what the focused tests do. A defect in the baseline rather than in this change.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behaviour compared | ⚠️ 3 changed, 0 new, 0 removed of 28 | three of the four stage 5 traces. The 24 baseline traces are identical on the two revisions, with no SQL and no API difference |
| Behaviour changed in code the pull request did not touch | ⚠️ the positions endpoint | it is not edited, and it now fails on an identifier the store used to resolve, see #1 |
| Places that should have the check but do not | ⚠️ the endpoints that read history | nothing tells a caller that memory mode cannot answer them, so they answer short or fail |
| Tests and recordings for the new behaviour | ✅ after stage 5 · ❌ before it | the project's 602 tests never start the server in memory mode |
| Database queries | ✅ clean | the change is confined to the in-memory store, the JDBC layer is not in the diff, and the baseline recordings that run the query builder against H2 are identical on both revisions |
| HTTP responses | ⚠️ 1 changed | fetch by identifier moves from 200 with the position to 400 with a null pointer error recorded inside the request |
| Intended changes confirmed by a recording | ✅ | the latest position of every device is unchanged, which is the behaviour the change exists to protect |
| Existing defect on the base revision | reported, scored as #2 | password login in memory mode, present on both revisions and untouched by this change |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature list

1. **Keep only the newest position per device** in the in-memory store.
2. **Discard a report whose fix time is older** than the one already held.

### Coverage matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| A device's trail over a time range | `MemoryModePositionHistoryTest#theTrailOfWhereADeviceHasBeenIsStillThere` | ✅ added at stage 5, fails on head → #1 |
| Fetch by the identifier the store returned | `MemoryModePositionHistoryTest#aPositionIdHandedBackByTheStoreCanStillBeFetched` | ✅ added at stage 5, fails on head → #1 |
| A late report | `MemoryModePositionHistoryTest#aDelayedReportThatArrivesOutOfOrderIsKept` | ✅ added at stage 5, fails on head → #1 |
| The latest position of every device | `MemoryModePositionHistoryTest#eachDeviceStillHasItsLatestPosition` | ✅ added at stage 5, the control, identical on both revisions |
| **The device cache loading a device whose position identifier resolves to nothing** | **no recording, on either revision** | ❌ **uncovered** — read from the source and marked as such in the drift section |
| **Memory mode anywhere in the project's own suite** | **no test** | ❌ **uncovered**, which is why the baseline was silent |

### Suggested labels

- **`sql`** — `MemoryStorage#getObjects` — memory mode answers the same condition language the database does, and labelling it is what lets a comparison show the two answering differently, which is both findings.
- **`security.authentication`** — [LoginService.java](src/main/java/org/traccar/api/security/LoginService.java) — #2 is an authentication path failing before it authenticates, which reads as an ordinary error unless the path is labelled.

### Behavioural drift

The intended drift is confined to the in-memory store, and the three changed recordings are
stage 5 traces of behaviour built on it. Normal database mode is untouched: the JDBC storage
layer is not in the diff and the twenty-four baseline recordings are identical on both revisions.
No permission or authentication behaviour changes either, with the security filter, the login
service and the permissions service appearing in the same order on both revisions.

Two things here are read from the source rather than seen in a recording. After a position is
stored the pipeline sets the device's position identifier to the one it was given, so when the
position was discarded that identifier refers to nothing, and the cache loads a device's latest
position by that identifier when the device is added, so it would load nothing. The focused
tests do not run the cache's device loading path.

The baseline alone was worth nothing here, and it said so: zero changed traces, no SQL
difference, no API difference, and not one recording containing the in-memory store. Read as "no
runtime effect", all three parts of #1 would have been missed.

### Size and what this cost

The codebase is 1,046 Java source files, about 115,600 lines, with 428 test classes and 602
tests. The baseline is twenty-four recordings from tests the project already had, with none added
for it, covering roughly a third of the behaviour that matters, strong on the decoders and the
position pipeline, thin on the REST API and the permissions model, and nothing at all on memory
mode. Four tests were added, and three of them are worth keeping permanently, since they are the
only tests in the project that run the server in memory mode and each pins a behaviour that is
silently different from database mode. The fourth is the control and is cheap to keep.

</details>

## Setup notes

Recording is the AppMap Java agent attached to the project's test task, in an ordinary clone
rather than a linked worktree, because the agent collects no git metadata inside one. The four
added tests live in `src/test/java/org/traccar/api/resource/MemoryModePositionHistoryTest.java`
and start the project's real web server with the in-memory database turned on, through a small
test server helper. No database and no container is needed for this case, because the store under
review is the in-memory one, and the project's own H2 backed tests remain in the baseline.
Authentication in the focused tests uses an API token rather than a password, for the reason in
finding #2.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
