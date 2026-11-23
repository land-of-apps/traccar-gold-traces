# traccar gold trace examples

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
