# AppMap Behavioral Review: OpenID login with no groups claim (PR 5861)

**Revisions:** `pr5861-head` (5ff93624ef, gold traces at f9b3132d2) vs `pr5861-base` (16099380b3, gold traces at 78869ebe9) · **Date:** 2026-09-21 ·
**Commit:** `5ff93624ef` Fix NPE in OpenID login when user has no groups (#5861)

> ⚠️ **How this review works.** Twenty-eight JUnit tests were recorded on both revisions with the
> AppMap Java agent: the application code each reaches, the exceptions raised inside it, and the
> SQL it runs against the project's own schema on H2. Twenty come from the project's suite. Eight
> were added at stage 5 of the protocol after the first comparison showed that no project test
> runs the OpenID provider or the login service. Timing and data values are excluded. Known noise
> read past: INSERT column order between JVM runs, and the probe's connection pool keepalive
> `SELECT ?`. One probe test asserts a refusal rather than a crash and fails by design on BASE;
> its recording is the finding.

## What the change does

When a person logs in through OpenID Connect and the server is configured to require or recognise
a group, traccar reads the provider's `groups` claim. Before this change a provider that left the
claim out crashed the callback. After it a missing claim means "no groups": no administrator
opinion, and a refusal when a group is required.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 1 · On BASE, a missing groups claim crashes the OpenID callback with a NullPointerException whenever `openid.allowGroup` or `openid.adminGroup` is set (#1, existing on BASE, fixed by HEAD) | none, the change is the fix |
| 🟢 Low | 0 | none |

Not merge blocking. The change does what the description says, on the recordings: the crash
becomes the same refusal a non-member gets, and the case that never crashed (no group configured)
is unchanged.

## Findings

### 🟡 Medium

- **1** · A provider that omits the groups claim crashes the callback on BASE.
  `userInfo.getStringListClaim(groupsClaimName)` returns null when the claim is absent and the
  next line calls `userGroups.contains(adminGroup)`
  ([src/main/java/org/traccar/database/OpenIdProvider.java:177](src/main/java/org/traccar/database/OpenIdProvider.java)).

  ```
  OpenIdLoginProbeTest.aProviderThatSendsNoGroupsClaimIsRefusedWhenAnAllowGroupIsRequired
  config: openid.allowGroup = staff, openid.adminGroup = admins. userinfo: sub, email, name, no groups.

  base:  OpenIdProvider#handleCallback
           -> token exchange, userinfo
           -> java.lang.NullPointerException  (OpenIdProvider.java:177)             test fails
         no LoginService call, no SQL

  head:  OpenIdProvider#handleCallback
           -> token exchange, userinfo
           -> java.security.GeneralSecurityException
              "Your OpenID Groups do not permit access"  (OpenIdProvider.java:183)  test passes
         no LoginService call, no SQL
  ```

  On BASE the person gets an unhandled error from the callback, on every server that configures a
  group, whenever their provider omits the claim (an empty group list is sent as an absent field
  by several providers). HEAD refuses them through the path meant for non-members. Neither
  revision reaches the login service or writes a row for this person, so nothing is exposed; the
  defect is availability of the login and an error that says nothing useful. Fixed by this change.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behavior compared | ⚠️ 3 changed, 0 new, 0 removed of 28 | one is #1, two differ only by the pool keepalive `SELECT ?`. The 20 project traces are unchanged |
| Behavior changed in code the PR did not touch | ✅ none | the only application node that differs is the exception class inside `handleCallback` |
| Intended change confirmed by a recording | ✅ | NullPointerException on BASE, GeneralSecurityException on HEAD, same position in the call tree |
| Missing claim with no group configured | ✅ unchanged | `aProviderThatSendsNoGroupsClaimStillLogsTheUserInWhenNoGroupIsRequired` passes on both, identical application nodes, user created with administrator false |
| Administrator sync from the 5801 change | ✅ unchanged | promotion, demotion, rename and the no-admin-group rows pass on both, one `UPDATE tc_users` each where the flag or name differs, none where they do not |
| Database queries | ✅ unchanged | no statement added or removed |
| Tests for the new behavior | ✅ after stage 5 · ❌ before it | the PR added no test |

<details>
<summary><b>Review detail</b>: features, coverage, drift</summary>

### Feature List

1. **A missing groups claim is "no groups"**, not a crash.
2. **A required group with no claim is refused** with the same exception as a non-member.
3. **No admin opinion without both an admin group and a claim**: the administrator value is null.

### Coverage Matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| Missing claim, group required, refused | `aProviderThatSendsNoGroupsClaimIsRefusedWhenAnAllowGroupIsRequired` (fails on base) | ✅ stage 5, and it is the drift → #1 |
| Missing claim, nothing required, login succeeds | `aProviderThatSendsNoGroupsClaimStillLogsTheUserInWhenNoGroupIsRequired` | ✅ unchanged |
| Claim present, admin group configured | the four admin-group probes | ✅ unchanged |
| Claim present, no admin group | the two no-admin-group probes | ✅ unchanged |
| Everything else the application does | 20 project traces | ✅ unchanged |

### Behavioral Drift

    aProviderThatSendsNoGroupsClaimIsRefusedWhenAnAllowGroupIsRequired

    base:  handleCallback raises NullPointerException, the test method raises AssertionFailedError
    head:  handleCallback raises GeneralSecurityException, the test method returns

    aFirstLoginFromTheAdminGroupCreatesAnAdministrator, withoutAnAdminGroupAnExistingPlainUserStaysAPlainUser

    Changed in digest by the position of the pool keepalive SELECT ? only. Noise.

</details>

<details>
<summary><b>Setup notes</b></summary>

Recorder, `appmap.yml`, database, identity provider and determinism as in the companion 5801 case.
JAVA_HOME Temurin 25.0.4.1, Gradle 9.3.1, AppMap Java agent 1.30.1 via Gradle plugin 1.2.0.

**Invocation record.**

    node $SKILL/appmap-gold-traces/assets/manage.mjs update --record
    node $SKILL/appmap-gold-traces/assets/manage.mjs covers --name 'OpenIdProvider#handleCallback'
    node $SKILL/appmap-review/assets/review.mjs compare --base pr5861-base --head pr5861-head
    Run in: the repository root of the traccar clone, on each branch in turn.

</details>

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
