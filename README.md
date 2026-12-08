# traccar gold trace examples

<!-- cover:start -->
## The issues in this repository

Each issue has its own folder with its own README and `reproduce.sh`. Pick one, open its folder, and follow "Reproduce it". The pictures are drawn from the recordings in that folder.

### [traccar: Accumulator reset stored with the current server time so the cache takes it](controls/traccar-accumulator-cache-overwrite/)

Diagrams to come.

### [traccar: the in-memory store fails when one thread lists what another is adding](controls/traccar-memory-storage-fails-under-concurrent-readers/)

Diagrams to come.

### [traccar: OpenID login crashes when the provider sends no groups claim](controls/traccar-openid-login-crashes-without-groups-claim/)

Diagrams to come.

### [traccar: No HTTP session for unauthenticated API requests, expired logins refused](controls/traccar-unauthenticated-session-creation/)

Diagrams to come.

### [traccar: in memory mode, only the latest position of each device is kept](traccar-memory-mode-latest-position/)

Diagrams to come.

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
