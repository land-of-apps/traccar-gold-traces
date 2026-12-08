# traccar: No HTTP session for unauthenticated API requests, expired logins refused

<!-- cover:start -->
## At a glance

Traccar's API filter created a login session for every request without credentials, and let a session whose login had expired keep using the API. PR 5693 stopped both. The review also noticed an anonymous `GET /api/session` still creates a session (low). **Access control (sessions), web requests.** Control: found blind on BASE; HEAD is the fix.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before the fix** (BASE `f2ea1dd2a0`): after expiry, the filter finds the session and the request is served. 200.

![sequence-base](diagrams/sequence-base.png)

**After the fix** (HEAD `af8a479ddd`, PR 5693): the filter invalidates the expired session and refuses the request. 401.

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
    stack          Java (17 on this revision), Gradle 9.1, Jersey 3 (JAX-RS) on Jetty 12 (ee10),
                   Guice, the project's own JDBC storage layer over H2 by default (MySQL, MariaDB,
                   PostgreSQL and SQL Server optional), Netty for the device protocols
    BASE           f2ea1dd2a0   the commit before the change
    HEAD           af8a479ddd   the change (squash commit of PR 5693)
    merged         28 Oct 2025
    pull request   5693 "Prevent creation of unnecessary sessions for unauthenticated requests and
                   invalidate expired sessions before establishing the security context, ensuring
                   expired logins cannot continue using the API."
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

traccar receives location reports from GPS devices over some two hundred device protocols, stores
them, and serves them to people through a REST API and a web client. A person logs in with an
email and password, or with a token, and the server keeps the login in an HTTP session cookie. A
request without a cookie can also carry an Authorization header. A permissions model decides which
users may see which devices and groups.

## What the change did

The API's security filter runs before every request. On BASE, when a request carried no
Authorization header, the filter asked the servlet container for the request's session and created
one if there was none, then looked for a login in it. The change asks for an existing session only,
so anonymous requests no longer get a session, and when the session carries a login expiration that
has passed, the session is invalidated and the caller is treated as not logged in.

## Stage 1: what was known

The pull request number, its title, and the two commits. Nothing else from the description or the
diff was read until stage 4, and the description itself was read at stage 6.

## Stage 2: the baseline, built with the gold trace skill on BASE

The setup skill's three commits, then the gold traces skill's bootstrap, on `appmap-base`.

- **Toolchain.** The build compiles for Java 17 and has no toolchain block, so the test JVM is the
  one that launches Gradle. The machine has JDK 20 and, in Gradle's own JDK cache from an earlier
  case, Temurin 25.0.4.1. Gradle 9.1.0 was launched with JAVA_HOME pointing at Temurin 25, which
  compiles for 17 and runs the tests. No Docker or Podman.
- **Build and tests as-is.** `./gradlew test`: 406 test classes, 537 tests, 0 failures, 25 skipped,
  three minutes. Almost every class is a protocol decoder test. The rest are handler, geofence,
  calendar, report and helper unit tests with Mockito mocks. No test on this revision runs the API,
  the storage layer against a database, the session code or the cache manager.
- **Recording.** The com.appland.appmap Gradle plugin 1.2.0, the latest on the plugin portal, which
  resolves agent 1.30.1. Its own `appmap` task extends Gradle's Test task and owns no test classes,
  so Gradle 9 skips it as NO-SOURCE and never attaches the agent. The agent is attached to the real
  test task behind `-Pappmap`, taking the jar from the plugin's `appmapAgent` configuration, with the
  task never up to date under that property. `-PappmapIgnoreTestFailures` sets `ignoreFailures` so a
  failing assertion still yields its recording. The property check is on Gradle's command-line
  properties, because the plugin's `appmap { }` extension also answers to `project.hasProperty`.
- **Layout.** One `appmap.yml` and one `gold_traces` at the repository root, `appmap_dir:
  build/appmap`, the plugin's output directory. Record command `./gradlew test -Pappmap
  -PappmapIgnoreTestFailures=true --console=plain --tests <Class.method>...`, built by the engine
  from `framework: gradle`.
- **Recording depth, decided from the stack.** `org.traccar` in full. Labeled: the API security
  filter `SecurityRequestFilter.filter` and the login service `security.authentication`, the
  permissions service's check methods `security.authorization`, `SessionResource.add` and `.get`
  `security.authentication`, `SessionResource.remove` `security.logout`, `SessionHelper.userLogin`
  `security.authentication`, the cache manager's reads `cache.read`, device and position updates
  `cache.update`, invalidations `cache.invalidate`. The storage layer (`DatabaseStorage`,
  `QueryBuilder`) is recorded in full and the agent captures the JDBC SQL itself. Jersey and Jetty
  were not recorded at stage 2: no project test reaches them. This is the depth a Jersey and Guice
  application with its own permissions service gets under the protocol.
- **Exclusions.** The first recording, a decoder test with 169 decoded messages, was 4.1 MB and
  dominated by bit and buffer helpers, the attribute map, cell tower construction and the config key
  plumbing. Excluded, each with a comment: the decoder byte helpers (`BitUtil`, `BcdUtil`,
  `BufferUtil`, `Checksum`, `DataConverter`, `DateBuilder`, `DateUtil`, `Parser`, `PatternBuilder`,
  `PatternUtil`, `UnitsConverter`, `StringUtil`, `AttributeUtil`), `ConfigKey`, the model plumbing
  (`ExtendedModel`, `CellTower.from`, `Network.addCellTower`, `WifiAccessPoint.from`), the decoder's
  timezone and device model lookups, the device session's attribute store, and the test base
  classes' buffer builders and assertion helpers. That recording went to 631 KB. The log formatter
  `helper.Log` was excluded at stage 5 (see there).
- **Coverage, from the project's own tests.** The whole suite was recorded once as a census, 495
  recordings, 17 MB. `covers --fresh` for `SecurityRequestFilter`, `PermissionsService`,
  `LoginService`, `SessionResource`, `SessionHelper`, `DatabaseStorage`, `QueryBuilder`,
  `CacheManager` and `ConnectionManager`: no recording runs any of them. Nineteen entries were
  chosen, one to three per subsystem, fewest events first, negative branches kept, every path from
  `discover`. `check --record` recorded each twice and found all stable. 240 KB sanitized:

      protocol decoding   OsmAnd (HTTP device protocol), Gotop (text), Galileo (binary)
      position pipeline   filter handler (passed and dropped positions), distance, computed attributes
      events              overspeed, motion, maintenance, alarm
      reports             trips, stops
      geofence, calendar  polygon, circle, polyline (inside and outside), a recurring calendar rule
      geocoder, forwarding, config

  Every one of them is unit-shaped by the engine's measure: no SQL, no HTTP, no label. That is a
  fact about this suite. The API resources with their permission checks, session handling, storage
  reads and writes and the cache manager have no test on this revision to record.

## Stage 3: the change applied

`appmap-head` at af8a479ddd, the four setup commits cherry-picked with no conflicts. The same 19
entries re-recorded with the same config: `check --record` found all stable, `update --dry-run`
reported "unchanged 19".

## Stage 4: the drift and the coverage, before adding anything

`appmap-review compare` of the two baselines: 0 changed of 19, no SQL difference, no API
difference. The baseline alone flagged nothing.

The diff was then read. One file, `SecurityRequestFilter.java`, sixteen lines added and ten
removed. With no Authorization header, `request.getSession()` became `request.getSession(false)`,
and a new branch invalidates the session when its expiration attribute is in the past. `covers` on
the committed baseline: `SecurityRequestFilter`, `PermissionsService`, `SessionHelper`,
`StatisticsManager`, `UserSecurityContext` all miss.

Behaviors the change touches that no unit or integration test covered on either branch, written
down before anything was added:

1. Whether an HTTP session is created for a request that carries no credentials: the 401 refusal
   path, and the public (`@PermitAll`) endpoints such as GET /api/server.
2. Whether a request whose session cookie points at a session with a past login expiration is still
   served or refused, and whether that session is invalidated.
3. The paths that must stay as they are: a password login followed by a request with the cookie is
   served, an Authorization header is served with no session, a cookie for a session with no login
   in it is refused, logout ends the login.

Session creation is decided in Jetty's session manager, not in `org.traccar`, so stage 5 widens the
recording to it.

## Stage 5: going deep on those behaviors, on both branches

- **Recording depth widened.** Jetty's `AbstractSessionManager.newSession` labeled
  `http.session.create` and `ManagedSession.invalidate` labeled `http.session.clear` (package
  `org.eclipse.jetty.session`), and `ServletApiRequest.getSession` recorded so each request's
  session lookup is visible. `http.session.create` is a project label in the taxonomy's style.
  `http.session.clear` is from the taxonomy.
- **Seven tests added**, `ApiSessionTest`, JUnit 5 in the project's style, first on HEAD and then
  cherry-picked onto BASE with no conflicts. They start the project's real `WebServer` (Jetty,
  Jersey, the Guice injector built the way `Main` builds it, H2 in memory with the project's own
  Liquibase schema) on a free port, register the first user, who becomes the administrator, and
  drive the API with `java.net.http.HttpClient`. All seven pass on HEAD.
  - No credentials, GET /api/devices: 401, and no session cookie in the response (fails on BASE: a
    cookie is set).
  - No credentials, GET /api/server, a public endpoint: 200, no session cookie (fails on BASE).
  - Password login, then GET /api/devices with the cookie: 200 (both).
  - Authorization: Basic header: 200 and no session cookie (both).
  - A token that expires in 1.5 seconds is issued and used to log in, the session is served, and after
    the expiration the same cookie is refused 401 (fails on BASE: still 200).
  - GET /api/session with no cookie answers 404 and hands out a session, and a request with that cookie
    and no login in it is refused 401 (both).
  - Login, DELETE /api/session, then the same cookie is refused 401 (both).
- **Recorded on both sides.** `discover` reported every one as adding coverage no existing entry
  had: the security filter, the login service, the permissions service, the session resource, the
  storage layer with its SQL against `tc_users`, `tc_devices`, `tc_actions` and the permission
  tables, HTTP routes, and the session labels. `-PappmapIgnoreTestFailures` is what makes the three
  failing recordings exist on BASE.
- **Two instrumentation effects found and fixed here.** First, the test class installs the
  application's logger (`Config` calls `Log.setupLogger`), and from then on every log line in the
  same test JVM runs the project's `Log$LogFormatter`, which appeared in one baseline trace
  (`FilterHandlerTest.testFilter`) recorded after it and made three of the new traces differ between
  two runs. The formatter decides nothing and was excluded. Second, the `-Pappmap` check was
  tightened to command-line properties, because the plugin's extension made a plain `gradlew test`
  record as well. Both changes were made as commits on both branches and every entry was
  re-recorded and re-checked.

- **A third, in the application, could not be fixed here.** The storage layer builds the column
  list of every INSERT from `ReflectionCache.getProperties`, a `HashMap` filled from
  `Class.getMethods()`, whose order is not the same in every JVM run. So the SQL text of an INSERT
  into `tc_actions` or `tc_users`, and the order of the query builder's per-column setter calls,
  can differ between two recordings of the same test, and the engine's two-run check then reports
  the trace as nondeterministic. The variation was confirmed by recording one test twice by hand
  and diffing the call sequences: only the column order differed. Every trace that writes a row
  is exposed to it. The review below treats a changed INSERT column order as noise and checks each
  changed trace for structural differences beyond it.

## Stage 6: what was found, and by which stage

- **The stage 2 baseline alone flagged nothing.** Zero traces changed. No project test on this
  revision runs the API, so no trace ran the one method the diff touched. The coverage matrix at
  stage 4 said so before any test was added.
- **The stage 5 tests showed the change, and one thing beside it.** Six of the seven new traces
  changed between the branches. In every one the difference is the same node: Jetty's `newSession`
  (`http.session.create`) under the security filter on BASE, absent on HEAD. In the expired-login
  trace the last request answers 401 on HEAD with `ManagedSession.invalidate` (`http.session.clear`)
  in the filter, where BASE answered 200 and ran the device query. The Authorization-header trace
  and the nineteen baseline traces are unchanged. No SQL changed.
- **The description, read now.** It says the change prevents "creation of unnecessary sessions for
  unauthenticated requests" and invalidates expired sessions "ensuring expired logins cannot
  continue using the API". The recordings confirm both for the security filter. They also show one
  unauthenticated request that still gets a session on HEAD: GET /api/session without a token,
  the request the web client makes on every page load to learn whether someone is logged in. The
  session resource reads the login from `request.getSession()`, which creates a session when there
  is none. On BASE the filter had created it, on HEAD the resource does. The response carries a
  session cookie on both branches. The description does not mention it.
- **The result: finding, low.** The change does what it says for the filter, nothing else changed,
  and the recordings show a behavior the description does not mention: an anonymous GET
  /api/session still creates a session, in the resource rather than the filter. The review in
  [REVIEW.md](REVIEW.md) names it as finding 1, low, with the one-line fix and the assertion that
  would show it. It also records, as finding 2, low and existing on both branches, that logout
  removes the login from the session without invalidating it, which the AppMap scanner flags. The
  same recording shows the cookie refused afterwards, so nothing is exposed.
- **Stability, for the record.** The final two-run check on HEAD found the three traces that write
  a row (the login tests) differing between runs in INSERT column order and setter order only, as
  the storage layer note above explains, and one of them was re-blessed. One earlier check run on
  HEAD aborted when `appmap sanitize` refused a recording whose outermost servlet filter had not
  returned when the test method ended (see the tooling notes). The committed baselines on both
  branches are sanitized and balanced.

## Tooling notes

- The com.appland.appmap Gradle plugin 1.2.0 does not attach the agent under Gradle 9: its `appmap`
  task is skipped as NO-SOURCE. The workaround is in `build.gradle`, behind `-Pappmap`, checked
  against `gradle.startParameter.projectProperties` because the plugin's `appmap { }` extension makes
  `project.hasProperty('appmap')` true on every run.
- The agent records only methods annotated `@Test`. `@BeforeAll` and `@BeforeEach` are outside the
  recording, which keeps the server start and the Liquibase migration out of every trace.
- The agent's servlet hooks know Jakarta servlet, so Jersey's `ServletContainer` on Jetty 12 ee10
  yields an `http_server_request` event per request, with the route and status. Requests made from
  the test with `java.net.http.HttpClient` are not recorded as client requests.
- A test class that changes JVM-global state (here the JDK logger's formatter) changes the shape of
  every later test's recording in the same run. The fix was an exclusion, not a test change.
- The agent's JUnit recording ends when the test method returns. When a Jetty thread is still
  unwinding the servlet filter chain at that moment, its outermost `doFilter` call has no return
  event, and `appmap sanitize` refuses the file ("failed trying to compute event stack"), which
  aborts the engine's check. It happened once in five check runs here, to the Authorization-header
  test, and the check was repeated.
- When a test's requests are served by different Jetty threads, the agent writes each thread's
  events as a block and the order of the blocks varies between runs, so the same requests can
  appear in a different order in two recordings of one test. The digest sees that as a change.
- The build has no toolchain block. The manifest does not name a JDK. the environment's JAVA_HOME
  The environment's JAVA_HOME must be a JDK 21 or newer for the later revisions of this project, and Temurin 25 was used here.

## Where the tests live and what they run against

- All tests are JUnit tests in the repository and run under the project's own Gradle build on both
  branches.
- The database is H2 in memory through the project's own `DatabaseStorage` and Liquibase changelog.
  H2 is the project's default database engine, not a stand-in. What it cannot show is a difference
  in how MySQL, MariaDB, PostgreSQL or SQL Server would behave on the same SQL. Nothing in this
  change touches SQL.
- Remote services: none are reached. The LDAP and OpenID providers are not configured, so the login
  service takes its password path. The project has no contract test against them.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first, with setup notes at the end
    files/base/        every file the setup added or changed on top of BASE: build.gradle, appmap.yml,
                       .gitignore, .gitattributes, the manifest, the sanitized baselines, the stage 5
                       test class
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

    7af691c30 config: AppMap recording of the tests via the Gradle plugin, attached behind -Pappmap
    88d4a619b exclusions: leave decoder byte helpers, model plumbing and test scaffolding out of the recordings
    dcc192cf8 commands: gold-traces manifest with the Gradle record command
    29e86fcd6 chore(gold-traces): establish baseline
    a080f2c30 stage 5: API session handling over HTTP, on both branches   (cherry-picked from appmap-head)
    0a23a8d69 chore(gold-traces): baseline for the API session coverage
    24debe4ce config: attach the agent only for a command-line -Pappmap   (cherry-picked)
    47d38fa8c exclusions: leave the log formatter out of the recordings   (cherry-picked)
    59138ffab commands: leave the JDK to the environment   (cherry-picked)
    117e08432 chore(gold-traces): re-bless after excluding the log formatter

On `appmap-head`, the first four cherry-picked (f46bd64aa, 5f6aae654, 34749b2d5, a9cf85374), then:

    c46587a58 stage 5: API session handling over HTTP, on both branches
    93d9b0dc4 chore(gold-traces): gold update for the session change
    e3983977f config: attach the agent only for a command-line -Pappmap
    aa55adbff exclusions: leave the log formatter out of the recordings
    5fc8c6a67 chore(gold-traces): re-bless after excluding the log formatter
    7b274bda0 commands: leave the JDK to the environment
    c1060b2ae chore(gold-traces): re-bless after the stability check

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
