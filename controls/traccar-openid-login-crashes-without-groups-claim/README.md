# traccar: OpenID login crashes when the provider sends no groups claim

<!-- cover:start -->
## At a glance

When OpenID sign-in required an allowed group and the provider sent no groups claim at all, Traccar crashed with a null pointer instead of refusing the login. The fix (in the same series as issue 5829) refuses it cleanly. **Access control, resiliency, web requests (OpenID callback).** Control: found blind on BASE; HEAD is the fix.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before the fix** (BASE): `handleCallback` raises `NullPointerException`.

![sequence-base](diagrams/sequence-base.png)

**After the fix** (HEAD): the login is refused with `GeneralSecurityException`, as intended.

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
                   groups and positions, a permissions model, and password, LDAP and OpenID
                   Connect login
    stack          Java 17 target, Gradle 9.3.1, Jersey 3 on Jetty 12, Guice, the project's own
                   JDBC storage layer over H2 by default, Nimbus OAuth 2 SDK for OpenID Connect
    BASE           16099380b3   the commit before the change (Rename Huabao to JT808 protocol)
    HEAD           5ff93624ef   the change, squash commit of PR 5861
    merged         25 Apr 2026
    pull request   5861 "Fix NPE in OpenID login when user has no groups"
    known bug      the one the PR fixes: a NullPointerException on the OpenID callback when the
                   userinfo has no groups claim and a group is configured
    outcome        HEAD is the fix, the defect is on BASE. The protocol found it blind at stage 5:
                   a probe named from the condition, not from the title, fails on BASE with the
                   NullPointerException out of OpenIdProvider.handleCallback and passes on HEAD
                   with a GeneralSecurityException, the refusal the code meant to give. A
                   known-bug control, reported and not counted as novel.

Provenance: this case was run on 21 Sep 2026 in the sandbox that ran the other traccar cases, from
the queue in the appmap-rules taxonomy (traccar 5931, 5801, 5861). It was not rerun on a clean
machine and has no control run without the AppMap agent attached. It shares its probe test and
recording setup with `traccar-openid-login-demotes-administrators-without-admin-group` (PR 5801),
which reads the same probe on two earlier revisions; the stage 2 and stage 5 sections there apply
here and are not repeated in full.

The protocol in [../PROTOCOL.md](../../PROTOCOL.md) was run as the reviewer of the merged pull
request. The review is in [REVIEW.md](REVIEW.md).

## What the application does

A person logs in through an OpenID Connect provider. On the callback traccar exchanges the code,
reads the userinfo endpoint and, when `openid.allowGroup` or `openid.adminGroup` is configured,
reads the `groups` claim to decide whether the person may log in and whether they are an
administrator. Providers differ on the claim: some send an empty list, some omit the field when the
person is in no group, some never send it unless asked for a scope.

## What the change did

One file, `OpenIdProvider.java`. On BASE `userInfo.getStringListClaim(groupsClaimName)` is used
without a null check, so a missing claim throws a `NullPointerException` from
`userGroups.contains(...)`. HEAD treats a missing claim as "no groups": the administrator value is
`null` (no opinion) unless both an admin group and a claim exist, and the allow-group check fails
closed with `GeneralSecurityException("Your OpenID Groups do not permit access")` when a group is
required and there is no claim.

## Stage 0: the prerequisites

On the BASE worktree, `./gradlew test` (whole suite, no agent), Temurin 25.0.4.1, Gradle 9.3.1:
566 tests completed, 25 skipped, and the only failure is the one stage 5 probe test that fails by
design on BASE. Every project test passes. No project test reaches the login service, the OpenID
provider or the storage layer against a database, so the real-request condition was met by the
probe: the project's Liquibase schema on H2, the real callback, a stand-in identity provider on
localhost, no application mock beyond the servlet request object.

## Stages 1 to 4

The setup and the 20-entry manifest from the companion case, cherry-picked onto both revisions.
Stage 2 on BASE: "seeded 20". Stage 3 on HEAD: "seeded 20". Stage 4: `compare` 0 changed of 20;
`covers` finds no baseline running `OpenIdProvider#handleCallback` or `LoginService#login`. The
behaviors written down before adding anything are the same four as the companion case; the one
this change is about is the fourth: a provider that sends no groups claim at all, with and without
a required group.

## Stage 5: the probe, on both branches

The same eight-test `OpenIdLoginProbeTest`. Results here:

| Probe | BASE | HEAD |
| --- | --- | --- |
| first login from the admin group creates an administrator | pass | pass |
| existing user added to the admin group becomes an administrator | pass | pass |
| existing administrator removed from the admin group is demoted | pass | pass |
| renamed user gets the new name on login | pass | pass |
| no admin group: existing administrator stays an administrator | pass | pass |
| no admin group: existing plain user stays a plain user | pass | pass |
| no groups claim, no group required: login succeeds | pass | pass |
| no groups claim, allow group required: refused, not a crash | **fail, NPE** | pass |

The first five rows pass on both because these revisions already carry PR 5801 and its follow-up
fix for issue 5829. The last row is this change. 28 entries recorded on each branch; `covers`
afterwards: 8 of 28 run `OpenIdProvider#handleCallback`.

## Stage 6: what was found, and by which stage

- **Stage 2 alone flagged nothing**: 0 of 20 changed, and `covers` said why.
- **Stage 5 found the defect on BASE.** The recording of
  `aProviderThatSendsNoGroupsClaimIsRefusedWhenAnAllowGroupIsRequired` on BASE has
  `OpenIdProvider#handleCallback` raising `java.lang.NullPointerException` at
  `OpenIdProvider.java:177`, after the token and userinfo calls and before any `LoginService` or
  SQL node. On HEAD the same call raises `java.security.GeneralSecurityException` at line 183.
  `compare` reports the trace as "changed function call to return void instead of exception"
  because the probe method itself no longer fails; the exception inside `handleCallback` changes
  class.
- **Stage 5 showed one thing the description does not say.** The seventh row, no claim and no
  group required, passes on both revisions and the traces are identical: the user is created, the
  flag is false. So the crash was confined to servers that configure a group. The description's
  wording ("when user has no groups") is right; the recording narrows it.
- **The result: known-bug control, defect on BASE, fixed by HEAD.** What a user saw on BASE: the
  callback returned a 500 from an unhandled NullPointerException for anyone whose provider
  omitted the claim, on every server with `openid.allowGroup` or `openid.adminGroup` set. HEAD
  refuses them with the same `GeneralSecurityException` path a non-member gets, which is the
  behavior the configuration asks for.

## Tooling notes

Unchanged from the companion case: the plugin and `-Pappmap` under Gradle 9, `@Test`-only
recording, closing the probe's Hikari pool in `@AfterEach`, INSERT column order varying between
runs. Two of the three "changed" traces in this comparison differ only by the position of the
pool's `SELECT ?` keepalive; the review reads past them.

## Where the tests live and what they run against

JUnit 5 tests in the repository, the project's Gradle build, H2 in memory through the project's
own storage layer and Liquibase schema. The identity provider is a stand-in on localhost with an
unsigned id token; the change is entirely in what traccar does with the userinfo it receives.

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

On `pr5861-base` (16099380b3):

    30a2cdd0e appmap: instrumentation and the manifest on the 5936 base revision  (cherry-picked)
    3de59b34a appmap: baseline gold traces on the 5861 base revision
    78869ebe9 appmap: focused probe for the changed symbols, added to the gold traces

On `pr5861-head` (5ff93624ef):

    57dfe51dc appmap: instrumentation and the manifest on the 5936 base revision  (cherry-picked)
    fc3b7d14c appmap: baseline gold traces on the 5861 head revision
    f9b3132d2 appmap: focused probe for the changed symbols, added to the gold traces

Repositories, commits, issue and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
