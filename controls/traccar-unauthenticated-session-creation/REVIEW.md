# AppMap Behavioral Review: No HTTP session for unauthenticated API requests, expired logins refused

**Revisions:** `appmap-head` (af8a479ddd, gold traces at c1060b2ae) vs `appmap-base` (f2ea1dd2a0, gold traces at 117e08432) · **Date:** 2026-09-17 ·
**Commits:** `af8a479ddd` Prevent creation of unnecessary sessions for unauthenticated requests and invalidate expired sessions before establishing the security context (PR 5693)

> ⚠️ **How this review works.** Twenty-six of the project's JUnit tests were recorded on both
> revisions with the AppMap Java agent (a gold trace: the HTTP request, the security filter it passes
> through, the application code it reaches, the SQL it runs, and here also the moment Jetty creates
> or destroys an HTTP session). Nineteen come from the project's own suite, one per subsystem. Seven
> were added at stage 5 of the protocol, after the first comparison showed that no project test runs
> the API at all. The two sets were compared. Timing and data values are excluded, so every change
> below is a real difference in what ran, with one caveat stated once: the storage layer builds the
> column list of every INSERT in an order that varies between JVM runs, so two recordings of a test
> that writes a row can differ in the SQL text and the setter order. Each changed trace was checked
> for differences beyond that, and none has any. The database is H2 in memory, the project's
> default engine. The tests added at stage 5 assert the head revision's stated behavior, so on the
> base revision three of them fail by design and their recordings show the old behavior.

## What the change does

A person uses traccar through its web client or its REST API. The server knows who is calling in
one of two ways: an Authorization header on the request, or a login kept in an HTTP session cookie
that the browser sends back. Before this change, every request without an Authorization header made
the server create a session cookie for the caller, whether or not anyone was logged in, including
requests it then refused. A login made with a token that expires kept working after the expiration
as long as the cookie was presented. The change makes the security filter look for an existing
session only, so anonymous callers get no cookie from it, and makes it throw away a session whose
login expiration has passed, so an expired login is refused. Logging in, logging out, and
Authorization headers work as before.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 0 | none |
| 🟢 Low | 2 · An anonymous GET /api/session still creates a session, in the resource rather than the filter (#1) · Logout clears the login but keeps the session (#2, existing on both revisions) | none before merge |

Not merge blocking. Every recorded difference between the two revisions is one the description
names, and every behavior the description names is confirmed by a recording. One anonymous request
the web client makes on every page load still creates a session. The change did not reach it, and
the description does not say so.

## Findings

### 🟢 Low

- **1** · An anonymous GET /api/session still creates a session. The web client asks GET
  /api/session on load to learn whether someone is logged in. On the base revision the security
  filter created the session for that request. On the head revision the filter no longer does, but
  the resource itself does: `SessionResource.get` reads the login from `request.getSession()`,
  which creates a session when there is none
  ([src/main/java/org/traccar/api/resource/SessionResource.java:87](src/main/java/org/traccar/api/resource/SessionResource.java)).
  The recording of `ApiSessionTest.testAnonymousSessionCookieRefused` shows Jetty's `newSession`
  moving from under the filter to under the resource, and the response carrying a session cookie on
  both revisions.

  ```
  GET /api/session, no cookie, no header

  base:  SecurityRequestFilter.filter -> getSession() -> newSession  (http.session.create)
           SessionResource.get       -> reads an empty session          -> 404, Set-Cookie
  head:  SecurityRequestFilter.filter -> getSession(false) -> nothing
           SessionResource.get       -> getSession() -> newSession    -> 404, Set-Cookie
  ```

  The fix is `request.getSession(false)` with a null check in `SessionResource.get`, the same
  change the filter received. The test that shows it is the one above, with an assertion that the
  404 carries no session cookie.

- **2** · Logout clears the login but keeps the session. `SessionResource.remove` removes the user
  id from the session and does not invalidate it
  ([src/main/java/org/traccar/api/resource/SessionResource.java:137](src/main/java/org/traccar/api/resource/SessionResource.java)).
  The AppMap scanner flags this in `ApiSessionTest.testLogoutClearsLogin` as "logout without session
  reset". The same cookie is refused afterwards, as the recording shows, so nothing is exposed. The
  session id simply lives on. This is the same on both revisions and is not caused by the change.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behavior compared | ⚠️ 6 changed, 0 new, 0 removed of 26 | all six are stage 5 traces of the API's session handling. The 19 baseline traces and the Authorization-header trace are unchanged |
| Behavior changed in code the PR did not touch | ✅ none | every changed node is Jetty's session creation or invalidation, reached from the one changed method or from the session resource it used to create sessions for (#1) |
| Places that should have the check but do not | 🟢 → #1 | the filter no longer creates sessions, the session resource still does for anonymous callers |
| Tests and recordings for the new behavior | ✅ after stage 5 · ❌ before it | no project test runs the API on either revision |
| Database queries | ✅ unchanged | the same queries on both revisions: the user lookup, the device list scoped by permission, the action log insert, the token key store |
| HTTP responses | ✅ as described | 401 without a cookie, 200 on the public endpoint without a cookie, 401 for the expired login. One new 401 in the expired-login trace where the base answered 200 |
| Intended changes confirmed by a recording | ✅ | no session for the refused request, none for the public endpoint, expired login refused and its session invalidated, header login unchanged, password login and logout unchanged |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature List

1. **Ask for an existing session only** in the security filter (`request.getSession(false)`), so a request with no Authorization header and no cookie gets no session.
2. **Refuse an expired login**: when the session's expiration attribute is in the past, invalidate the session and treat the caller as not logged in.
3. **Keep everything else**: Authorization header, password login, session lookups for a valid login, logout.

### Coverage Matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| No session for a refused anonymous request | `ApiSessionTest.testUnauthenticatedRequestRefusedWithoutSession` (fails on base: cookie set) | ✅ added at stage 5, and it is the drift |
| No session for an anonymous request to a public endpoint | `ApiSessionTest.testPermitAllRequestWithoutSession` (fails on base) | ✅ added at stage 5, and it is the drift |
| Expired login refused, session invalidated | `ApiSessionTest.testExpiredTokenLoginRefused` (fails on base: 200) | ✅ added at stage 5, and it is the drift |
| Password login then a request with the cookie | `ApiSessionTest.testSessionLoginThenRequest` | ✅ added at stage 5, outcome unchanged, session creation moved (see drift) |
| Authorization header, no session | `ApiSessionTest.testBasicAuthorizationWithoutSession` | ✅ added at stage 5, unchanged |
| A cookie for a session with no login is refused | `ApiSessionTest.testAnonymousSessionCookieRefused` | ✅ added at stage 5 → #1 |
| Logout ends the login | `ApiSessionTest.testLogoutClearsLogin` | ✅ added at stage 5 → #2 |
| Everything else the application does | 19 baseline traces | ✅ unchanged |

Before stage 5 every row but the last was ❌: `covers` found no baseline running
`SecurityRequestFilter`, `PermissionsService`, `SessionHelper`, `StatisticsManager` or
`UserSecurityContext`, and the census of all 495 project recordings had the same misses.

### Suggested Labels

None needed. The stage 2 configuration labels the security filter, the login service and the
session resource. Stage 5 added `http.session.create` on Jetty's `AbstractSessionManager.newSession`
and `http.session.clear` on `ManagedSession.invalidate`. Both appear in the changed traces.

### Behavioral Drift

Six traces changed, all added at stage 5, none from the baseline.

    any request without an Authorization header

    base:  SecurityRequestFilter.filter (security.authentication)
             -> ServletApiRequest.getSession -> AbstractSessionManager.newSession (http.session.create)
    head:  SecurityRequestFilter.filter
             -> ServletApiRequest.getSession(false), no session created

    This is the change. It appears in every changed trace, once per request.

    GET /api/devices with an expired login (the last request of testExpiredTokenLoginRefused)

    base:  filter reads the login from the session -> PermissionsService.getUser -> SQL
             -> DeviceResource.get -> SQL -> 200
    head:  filter reads the expiration -> ManagedSession.invalidate (http.session.clear) -> 401

    login (POST /api/session, and GET /api/session with a token)

    base:  filter creates the session, SessionHelper.userLogin invalidates it and creates the login's
    head:  filter creates none, SessionHelper.userLogin creates one, invalidates it, creates the login's

    Same outcome, the throwaway session moved from the filter to the helper. SessionHelper.userLogin
    calls getSession().invalidate() and then getSession(), so a login still costs two sessions.
    Existing behavior on both revisions, not a finding.

    GET /api/session without a token (testAnonymousSessionCookieRefused)

    base:  filter creates the session, the resource reads it, 404 with a cookie
    head:  filter creates none, the resource creates it, 404 with a cookie      -> #1

The nineteen baseline traces, which cover the protocol decoders, the position pipeline, the event
handlers, reports, geofences, calendars, the geocoder, forwarding and configuration, are unchanged
in digest between the two revisions. The Authorization-header trace is unchanged too.

</details>

<details>
<summary><b>Setup notes</b></summary>

**Recorder.** AppMap Java agent 1.30.1, resolved by the com.appland.appmap Gradle plugin 1.2.0,
JUnit recordings, one per test. The plugin's own `appmap` task is skipped by Gradle 9.1.0 as
NO-SOURCE, so the agent is attached to the test task behind `-Pappmap`, checked against Gradle's
command-line properties because the plugin's extension makes `project.hasProperty('appmap')` true.
Record command: `./gradlew test -Pappmap -PappmapIgnoreTestFailures=true --console=plain --tests
<Class.method>...`, built by the engine from `framework: gradle`. `-PappmapIgnoreTestFailures` sets
`ignoreFailures = true` so a failing assertion still yields its recording. JAVA_HOME was Temurin 25.

**appmap.yml.** `org.traccar` in full, with the decoder byte helpers, the model plumbing, the test
scaffolding and the log formatter excluded. The security filter, login service, session resource and
helper labeled `security.authentication` and `security.logout`, the permissions service
`security.authorization`, the cache manager `cache.read`, `cache.update`, `cache.invalidate`. Added at
stage 5: `org.eclipse.jetty.session` `AbstractSessionManager.newSession` as `http.session.create` and
`ManagedSession.invalidate` as `http.session.clear`, and `org.eclipse.jetty.ee10.servlet`
`ServletApiRequest.getSession`.

**Deviation: JDK.** The build compiles for Java 17 with no toolchain block. Temurin 25, already in
Gradle's JDK cache, launched Gradle and ran the tests.

**Deviation: database.** H2 in memory through the project's own storage layer and Liquibase schema.
H2 is the project's default engine. No other engine was run. Nothing in this change touches SQL.

**Determinism.** Three sources. The stage 5 test class installs the application's logger, and from
then on the project's `Log$LogFormatter` ran on every log line in the same JVM and changed one
baseline trace recorded after it. The formatter was excluded and every entry re-recorded on both
revisions. The storage layer's INSERT column order and setter order vary between JVM runs
(`ReflectionCache.getProperties` fills a `HashMap` from `Class.getMethods()`), so the engine's
two-run check reports the traces that write a row as nondeterministic. And when a test's requests
are served by different Jetty threads, the agent writes each thread's events as a block whose order
varies between runs. The last two cannot be fixed in a test. The six changed traces were read node
by node with this in mind.

**Deviation: sanitize.** One check run aborted when `appmap sanitize` refused a recording whose
outermost servlet filter had not returned when the test method ended. The check was repeated. Every
committed baseline is sanitized and has balanced call and return events.

**Invocation record.**

    node $SKILL/appmap-gold-traces/assets/manage.mjs check  --dir gold_traces --record
    node $SKILL/appmap-gold-traces/assets/manage.mjs update --dir gold_traces
    node $SKILL/appmap-review/assets/review.mjs compare --base appmap-base --head appmap-head --dir gold_traces
    Run in: the repository root of the traccar clone, on each branch in turn.

</details>

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
