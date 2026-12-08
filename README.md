# traccar gold trace examples

<!-- cover:start -->
## The issues in this repository

Each issue has its own folder with its own README and `reproduce.sh`. Pick one, open its folder, and follow "Reproduce it". The pictures are drawn from the recordings in that folder.

### [traccar: Accumulator reset stored with the current server time so the cache takes it](controls/traccar-accumulator-cache-overwrite/)

Resetting a device's accumulators (odometer, engine hours) writes a new position, but on databases that truncate the stored server time, the cache refused it as older than the one it held. The next report kept counting from the old distance. The PR made the cache accept the reset. **Data integrity, caching, SQL, web requests.** Control: found blind on BASE; HEAD is the fix.

[![What goes wrong](controls/traccar-accumulator-cache-overwrite/diagrams/issue-flow.svg)](controls/traccar-accumulator-cache-overwrite/)

<details><summary>Show the before and after traces</summary>

**Before the fix** (BASE): the cache's `updatePosition` returns at once and keeps the old position.

![sequence-base](controls/traccar-accumulator-cache-overwrite/diagrams/sequence-base.png)

**After the fix** (HEAD): the cache takes the reset copy and prunes the older positions.

![sequence-head](controls/traccar-accumulator-cache-overwrite/diagrams/sequence-head.png)

</details>

Reproduce: [controls/traccar-accumulator-cache-overwrite/](controls/traccar-accumulator-cache-overwrite/) (see its README).

### [traccar: the in-memory store fails when one thread lists what another is adding](controls/traccar-memory-storage-fails-under-concurrent-readers/)

In memory mode, Traccar's store kept devices in a plain HashMap. Listing devices while other threads added them crashed the readers with `ConcurrentModificationException`, and updating an object that wasn't there threw a null pointer. The fix made the store safe for concurrent use. **Resiliency (concurrency), data access.** Control: found blind on BASE; HEAD is the fix.

[![What goes wrong](controls/traccar-memory-storage-fails-under-concurrent-readers/diagrams/issue-flow.svg)](controls/traccar-memory-storage-fails-under-concurrent-readers/)

<details><summary>Show the before and after traces</summary>

**Before the fix** (BASE): all four readers' `getObjects` calls raise `ConcurrentModificationException`.

![sequence-base](controls/traccar-memory-storage-fails-under-concurrent-readers/diagrams/sequence-base.png)

**After the fix** (HEAD): the same reads return lists and the test passes.

![sequence-head](controls/traccar-memory-storage-fails-under-concurrent-readers/diagrams/sequence-head.png)

</details>

Reproduce: [controls/traccar-memory-storage-fails-under-concurrent-readers/](controls/traccar-memory-storage-fails-under-concurrent-readers/) (see its README).

### [traccar: OpenID login crashes when the provider sends no groups claim](controls/traccar-openid-login-crashes-without-groups-claim/)

When OpenID sign-in required an allowed group and the provider sent no groups claim at all, Traccar crashed with a null pointer instead of refusing the login. The fix (in the same series as issue 5829) refuses it cleanly. **Access control, resiliency, web requests (OpenID callback).** Control: found blind on BASE; HEAD is the fix.

[![What goes wrong](controls/traccar-openid-login-crashes-without-groups-claim/diagrams/issue-flow.svg)](controls/traccar-openid-login-crashes-without-groups-claim/)

<details><summary>Show the before and after traces</summary>

**Before the fix** (BASE): `handleCallback` raises `NullPointerException`.

![sequence-base](controls/traccar-openid-login-crashes-without-groups-claim/diagrams/sequence-base.png)

**After the fix** (HEAD): the login is refused with `GeneralSecurityException`, as intended.

![sequence-head](controls/traccar-openid-login-crashes-without-groups-claim/diagrams/sequence-head.png)

</details>

Reproduce: [controls/traccar-openid-login-crashes-without-groups-claim/](controls/traccar-openid-login-crashes-without-groups-claim/) (see its README).

### [traccar: No HTTP session for unauthenticated API requests, expired logins refused](controls/traccar-unauthenticated-session-creation/)

Traccar's API filter created a login session for every request without credentials, and let a session whose login had expired keep using the API. PR 5693 stopped both. The review also noticed an anonymous `GET /api/session` still creates a session (low). **Access control (sessions), web requests.** Control: found blind on BASE; HEAD is the fix.

[![What goes wrong](controls/traccar-unauthenticated-session-creation/diagrams/issue-flow.svg)](controls/traccar-unauthenticated-session-creation/)

<details><summary>Show the before and after traces</summary>

**Before the fix** (BASE `f2ea1dd2a0`): after expiry, the filter finds the session and the request is served. 200.

![sequence-base](controls/traccar-unauthenticated-session-creation/diagrams/sequence-base.png)

**After the fix** (HEAD `af8a479ddd`, PR 5693): the filter invalidates the expired session and refuses the request. 401.

![sequence-head](controls/traccar-unauthenticated-session-creation/diagrams/sequence-head.png)

</details>

Reproduce: [controls/traccar-unauthenticated-session-creation/](controls/traccar-unauthenticated-session-creation/) (see its README).

### [traccar: in memory mode, only the latest position of each device is kept](traccar-memory-mode-latest-position/)

Traccar can run without a database (memory mode). PR 5936 made that mode keep only each device's latest position, which is its intent, but three API behaviours still offered there break: position history comes back short, fetching a position by an id the server itself issued fails with a null pointer (400), and a late report is silently dropped. **Resiliency, web requests, data loss.** Novel, medium. Database mode is unaffected.

[![What goes wrong](traccar-memory-mode-latest-position/diagrams/issue-flow.svg)](traccar-memory-mode-latest-position/)

<details><summary>Show the before and after traces</summary>

**Before** (BASE `9aea33b841`): the position is found by its id and returned. 200.

![sequence-base](traccar-memory-mode-latest-position/diagrams/sequence-base.png)

**After** (HEAD `f8f043d983`, PR 5936): the store dropped that position; `getJson` hits a null and the API answers 400.

![sequence-head](traccar-memory-mode-latest-position/diagrams/sequence-head.png)

</details>

Reproduce: [traccar-memory-mode-latest-position/](traccar-memory-mode-latest-position/) (see its README).

### [traccar: OpenID login demotes every administrator when no admin group is configured](traccar-openid-login-demotes-administrators-without-admin-group/)

PR 5801 made OpenID logins sync each user's administrator flag. On servers with no admin group configured, it demotes every administrator on their next login. **Access control, SQL, web requests (the OpenID callback).** Novel: the review found it blind from the recordings; upstream found it three weeks later as issue 5829.

[![What goes wrong](traccar-openid-login-demotes-administrators-without-admin-group/diagrams/issue-flow.svg)](traccar-openid-login-demotes-administrators-without-admin-group/)

<details><summary>Show the before and after traces</summary>

**Before the change** (BASE `5288bee04a`): an existing administrator signs in through OpenID. Their row is read and returned unchanged; the test passes.

![sequence-base](traccar-openid-login-demotes-administrators-without-admin-group/diagrams/sequence-base.png)

**After the change** (HEAD `b4a2743c6c`, PR 5801): the same sign-in now writes `administrator = false` back. The test fails.

![sequence-head](traccar-openid-login-demotes-administrators-without-admin-group/diagrams/sequence-head.png)

</details>

Reproduce: [traccar-openid-login-demotes-administrators-without-admin-group/](traccar-openid-login-demotes-administrators-without-admin-group/) (see its README).
<!-- cover:end -->

AppMap gold trace review cases for traccar: each case folder holds the setup files Devin wrote (appmap.yml, the gold trace manifest, focused tests, setup scripts), the recordings, the review, and a `reproduce.sh` that rebuilds it.

How every case is built is in [PROTOCOL.md](PROTOCOL.md). Folder layout is the same as the original `evlawler/goldtrace-examples` repository, so relative paths in the scripts still work.

## Cases

- [`controls/traccar-accumulator-cache-overwrite`](controls/traccar-accumulator-cache-overwrite) — from `main`
- [`traccar-memory-mode-latest-position`](traccar-memory-mode-latest-position) — from `main`
- [`controls/traccar-memory-storage-fails-under-concurrent-readers`](controls/traccar-memory-storage-fails-under-concurrent-readers) — from `main`
- [`controls/traccar-openid-login-crashes-without-groups-claim`](controls/traccar-openid-login-crashes-without-groups-claim) — from `main`
- [`traccar-openid-login-demotes-administrators-without-admin-group`](traccar-openid-login-demotes-administrators-without-admin-group) — from `main`
- [`controls/traccar-unauthenticated-session-creation`](controls/traccar-unauthenticated-session-creation) — from `main`

Copied from `evlawler/goldtrace-examples` on 2026-11-23. That repository is unchanged and still holds the full history and Devin's original branches.
