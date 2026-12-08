# Spark migration

## SPARK-01 · Own enrollment reads

Activity Details and My Enrollments read the signed-in user's enrollments directly from Firestore. The repository checks the Firebase Auth UID against the expected app session, decodes the exact timestamp revision, and preserves cancellation and completion notes. Reads fetch from the server.

| Operation | SDK query | Index |
| --- | --- | --- |
| Own enrollment for an activity | Direct server read by canonical document ID. A missing enrollment in the caller's ID namespace returns no record. An existing record requires matching ownership. | Document key. |
| My Enrollments | `studentId == auth.uid`, ordered by `updatedAt DESC, document ID DESC`. Fetch up to 26, expose 25, and pass the exact timestamp and ID of the last consumed record to `startAfter`. | Existing composite on `studentId ASC, updatedAt DESC`, with the implicit descending document-ID suffix. |

Rules require an active `STUDENT` or `HIGHSCHOOL_STUDENT` profile. The owner field must match the Auth UID, and list queries must use the owner constraint and a limit of at most 26. Changed revisions can move records between pages. The list deduplicates by enrollment ID and supports refreshing. The original read callables remain available for local regression tests.

## SPARK-02 · Student signup

Android uses `FirebaseFirestore.runTransaction` for `applyToActivity`. Each attempt reads the caller profile, the activity, and the canonical enrollment. The existing activity timestamps still define one shared enrollment window and capacity. For an explicit schedule, `startsAt` is the first term's start. A legacy activity uses its existing start. Rules enforce the cutoff using server request time.

One successful commit writes both documents:

| Document | Required write |
| --- | --- |
| `enrollments/v1.<base64url(activityId)>.<base64url(auth.uid)>` | Create with `activityId`, `studentId`, `status = ACTIVE`, and server audit timestamps. A `CANCELLED` record can return to `ACTIVE` with the original `createdAt`, a newer server `updatedAt`, and previous cancellation and completion notes cleared. `ACTIVE` and `COMPLETED` records cannot undergo signup. |
| `activities/{activityId}` | Increase `reservedSeatCount` by exactly one and set `updatedAt` to the same server request time. The activity must already be `PUBLISHED`, before its first term, and below its positive capacity. All other fields remain identical. |

Both ID components use unpadded Base64URL over UTF-8, matching FB-13 and the existing seed. Rules derive the ID from the activity and Auth UID. Each rule checks the other document's post-write state with `getAfter()`. The activity rule verifies a pending change from an absent or cancelled enrollment to an active enrollment for the canonical path. The enrollment rule verifies the matching counter increment. The separate activity-management permission explicitly excludes any change to `reservedSeatCount` and preserves the school scope and the capacity floor. An eligible client can directly check a missing enrollment in its own encoded UID namespace during the transaction. Existing records still require field ownership. Unsupported enrollment transitions, standalone writes, other-owner reads and hard deletion remain denied.

The normal signup write paths make at most seven document access calls for the activity and six for the enrollment, including the uncached profile and optional catalog lookups. Both fit within the per-write and atomic-operation limits. [Firestore rules access limits](https://firebase.google.com/docs/firestore/security/rules-conditions#access_call_limits)

The repository rereads the confirmed enrollment and returns the exact server revision. Activity Details refreshes the activity and reconciles uncertain outcomes by rereading the enrollment. A device must be online for signup. Firestore retries transaction conflicts, and the app does not blindly resubmit a request with an uncertain result. No new indexes or schema migration are needed.

### Verification

| Check | Result |
| --- | --- |
| Android debug and release assembly, JVM tests, and debug lint | Passed. The JVM suite contains 125 tests. |
| Android emulator enrollment instrumentation | Passed on API 37 via ADB. The test exercised signup for both eligible roles, owner reads, duplicate rejection, cancellation and reactivation. The local seed verified 40 Auth sign-ins and profiles. |
| Offline Node enrollment, account management, and answer unit tests | 31 passed. |
| Rules compiler and in-process rules regression | 356 checks passed, including both write directions, new signup, reactivation, owner reads and forged writes. |
| Local Rules suites | Enrollment reads and transactions passed, including the last-seat race. Activity and identity suites also passed. |
| Cloud enrollment candidate | All 12 Rules checks passed using the exact staged source in an isolated emulator. Both clients in the race read the last free seat. One committed and the final count was one. |
| Local callable regression | 11 passed, including the original signup baseline. |
| Existing forum Rules suite | The SPARK-02 run surfaced an exact question-ID query failure. SPARK-03 fixes and verifies it below. |

The live Rules suite exposed a permission error for a missing enrollment read via an exact-ID query. Android now uses a direct document read under the owner-scoped `get` rule. The paginated query continues to constrain `studentId`.

### Scoped cloud configuration

The verified project is `a-sta-sad-dev` (project number `1055832708339`). Billing is disabled, email/password Auth is enabled, and the default Firestore database is Standard in `europe-west3`. Before staging, Firestore had deny-all Rules and no composite indexes. A read-only inventory returned no root collection names.

The staged configuration in [firebase/spark-enrollment](../firebase/spark-enrollment/) permits self-profile reads, eligible activity detail reads, owner-only enrollment reads, atomic student signup, self-cancellation, and self-completion. Other activity mutations and collections remain denied in this cloud stage. The only index is the owner/`updatedAt` index for My Enrollments. The repository's default Firebase configuration remains the full emulator baseline.

SPARK-02 released ruleset `ae83d7e3-b7f9-4048-86b6-9713c09d7f49` after the original deny-all release `24aaeda9-ba16-4707-b591-13df51d1f831`. SPARK-03 supersedes the SPARK-02 ruleset and retains it as the rollback target. The signup-only release introduced the enrollment index `CICAgOjXh4EK`.

To test the scoped release with the exact staged policy, prefix either enrollment emulator command below with `SPARK_CLOUD_ENROLLMENT_RULES=1`. The existing index requires no redeployment for SPARK-03.

### Run locally on macOS

Use a Firebase-supported JDK and run these commands from the repository root. Run the emulator suites sequentially with their ports free.

```sh
./gradlew :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest
node --test functions/test/enrollments.test.js functions/test/accountManagement.test.js functions/test/answers.test.js

npm exec --yes --package=node@22 -- npm ci --prefix functions --ignore-scripts
npm exec --yes --package=node@22 -- npm install --prefix functions/test/rules --no-package-lock --ignore-scripts
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark02 "npm --prefix functions/test/rules run test:enrollment-writes"
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark01 "npm --prefix functions/test/rules run test:enrollments"
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-fb12 "npm --prefix functions/test/rules run test:activities"
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only auth,firestore,functions --project demo-asta-sad-fb13 "npm --prefix functions run test:enrollments:emulator"
```

Use the seeded debug workflow and `FirebaseEnrollmentEmulatorTest` for an Android smoke test. [Android enrollment verification](ENROLLMENT_TRANSACTIONS.md#verify-android-enrollment)

## SPARK-03 · Self-cancellation

### Forum regression

The previous exact-ID lookup combined the document ID and published status as a collection query. The Firestore emulator treated it as a list read and returned a permission error where the test expected an empty result. Question details now use a server document read. A published question can be fetched by ID. Hidden and missing IDs both take the restricted path. The feed still queries only published questions. The complete forum Rules suite passed using the existing forum permissions.

### Atomic cancellation contract

The Android repository obtains the Auth UID and reads the caller's profile and canonical enrollment in a Firestore transaction. It checks the activity count when the activity is readable. For cancelled and removed activities, the student still cannot read the activity document. The transaction submits an atomic increment transform of `-1`, and Rules read the existing activity and proposed state to enforce the decrement. The same transform is used for published activities. No additional client read permissions are granted.

- The enrollment must belong to the active student or high-school student and use the existing canonical ID. An active enrollment must match the caller's exact expected `updatedAt`, including nanoseconds.
- The enrollment changes to `CANCELLED`, stores the trimmed reason (1 to 1,000 characters), records the exact prior revision in `cancelledFromUpdatedAt`, and receives a server `updatedAt` later than the prior revision. The document ID, enrollment owner, activity ID, `createdAt`, and existing completion note stay intact. Legacy cancelled records can omit the new revision field. Reactivation clears it.
- The corresponding activity loses exactly one reserved seat and receives the same server update time. It must have a positive reservation count within capacity. The cancellation accepts published, cancelled, or removed activities, including ended activities. Other activity fields cannot change in that write.
- Both Rules use `getAfter()` to require the paired change. The activity rule derives the enrollment path from the Auth UID. The enrollment rule checks the exact prior revision and the counter delta. The manager activity-update rule still excludes reservation counter changes.
- A repeat against an already-cancelled record is a no-op. A delayed request cannot cancel a later active revision. If an in-flight request is rejected or has an uncertain outcome, Activity Details rereads the current enrollment and activity state before offering another action.

### Verification

| Check | Result |
| --- | --- |
| Local Rules suites | Forum 8, activity 12, identity 10, owner reads 5, signup 7, cancellation 6 passed. |
| Scoped cloud Rules candidate | Owner reads 5, signup 7 and cancellation 6 passed using the exact release candidate in isolated emulators. |
| Race tests | One cancellation released the seat, with the winning reason preserved. A stale cancellation could not release a later re-enrollment. The SPARK-02 final-seat signup race also passed. |
| Backend regression | 31 unit tests and 11 callable emulator tests passed, including professor roster management and its capacity race. |
| Android build, JVM tests and lint | Debug, release, and instrumentation APKs assembled. All 125 JVM tests passed. Debug lint reported zero errors and 25 warnings. |
| Android enrollment instrumentation | Passed. Both eligible roles signed up. The test rejected a stale revision, cancelled a removed activity, and confirmed that a repeat preserved the reason and seat count. |
| Android forum instrumentation | Passed. The test exercised published lookup, restricted missing IDs, feed filters, and question creation by a high-school account. |

Run the new suite locally with free emulator ports. Prefix the command with `SPARK_CLOUD_ENROLLMENT_RULES=1` to test the scoped cloud candidate.

```sh
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark03 "npm --prefix functions/test/rules run test:enrollment-cancellation"
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-forum "npm --prefix functions/test/rules run test:questions"
```

### Cloud release and rollback

The scoped SPARK-03 Rules were deployed to `a-sta-sad-dev` after verifying project number `1055832708339`, disabled billing, and the preceding ruleset. The SPARK-03 ruleset is `b799f5a0-d5dd-4ce9-9e04-6d730ec391e7`, published at 2026-12-04 01:17 UTC. Its source matches the tested file byte for byte. The existing enrollment index `CICAgOjXh4EK` is `READY`. An unauthenticated cloud enrollment list returned HTTP 403. The cloud release contains only the scoped enrollment Rules. Authenticated writes were verified with the local client SDKs against the emulator.

```sh
firebase deploy --only firestore:rules --project a-sta-sad-dev --config firebase/spark-enrollment/firebase.json --non-interactive
```

To roll back SPARK-03, restore the previous scoped ruleset `ae83d7e3-b7f9-4048-86b6-9713c09d7f49` on the default Firestore release. The rollback restores signup and owner reads and closes direct self-cancellation. Existing enrollment documents and the listing index can be retained.

## SPARK-04 · Self-completion

Android uses `runTransaction` to read the current Auth user's profile, canonical enrollment, and activity. An active student or high-school student can complete their own `ACTIVE` record only when its exact `updatedAt` still matches the expected revision. The activity must be published and its last term must have ended. Legacy activities use their existing `endsAt`. Explicit schedules use the last term's end, which must match the parent `endsAt`. The trusted schedule writer sorts and validates the terms. Rules check the cutoff using `request.time`.

The only write is to the enrollment. It sets `status = COMPLETED`, records the prior revision as `completedFromUpdatedAt`, and assigns a newer server-generated `updatedAt`. A nonblank completion note is trimmed and limited to 1,000 characters. Blank and omitted notes store no field. Existing document IDs, `createdAt`, ownership, and cancellation history stay intact. The revision field is optional for records completed via the older callable. Rules compare the activity's existing and post-write states to reject any accompanying edit. A completed participant still occupies one reserved seat.

A repeated completion or a stale revision cannot change the first completion note. When cancellation and completion race, one transition wins. A winning cancellation releases exactly one seat. A winning completion retains the seat. After a rejected or uncertain operation, Activity Details reads the current enrollment and activity before it offers another action.

### Verification

| Check | Result |
| --- | --- |
| Local Firestore Rules | 54 passed across completion, cancellation, signup, owner reads, activity, identity, and forum. |
| Exact scoped cloud Rules | 24 passed across completion, cancellation, signup, and owner reads. |
| Concurrent client transactions | Completion versus cancellation and duplicate completion each committed once. The activity retained its seat on completion and released one seat on cancellation. |
| Backend regressions | 31 Node unit tests and 11 callable emulator tests passed, including professor roster and capacity behavior. |
| Android builds and unit tests | Debug, release, and instrumentation APKs assembled. All 125 JVM tests passed. Lint found zero errors and 25 warnings. |
| Android emulator | All 3 instrumentation tests passed. They covered completion for both eligible roles, exact revisions, retained seats, signup and cancellation, and published forum access. |

Run the completion suite with local emulator ports free. Set `SPARK_CLOUD_ENROLLMENT_RULES=1` to test the exact scoped Rules candidate.

```sh
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark04 "npm --prefix functions/test/rules run test:enrollment-completion"
```

### Cloud release and rollback

The scoped SPARK-04 Rules were deployed to `a-sta-sad-dev` (project number `1055832708339`) after verifying the previous release and confirming that billing was disabled. Ruleset `064c8a6c-ed1f-429b-a008-a512945ef3e5` was released on 2026-12-04 at 01:43 UTC. The live Rules match the exact emulator-tested source. The existing enrollment index `CICAgOjXh4EK` is `READY`. An unauthenticated enrollment list returned HTTP 403.

The release changed only Firestore Rules. To roll back completion, restore ruleset `b799f5a0-d5dd-4ce9-9e04-6d730ec391e7` on the default Firestore release. That ruleset retains owner reads, signup, and self-cancellation. Existing enrollment records and the index can be retained.

## SPARK-05 · Participant roster reads

The Android roster queries `enrollments` with `activityId == selectedActivityId` and orders by `updatedAt DESC, document ID DESC`. Each request asks for up to 26 rows, displays 25, and uses the last displayed row's exact timestamp and ID for the cursor. Statuses share the same chronological order. Active, cancelled, and completed records are visible to authorized managers, including rosters for soft-removed activities. The single-participant query uses equality on both `activityId` and `studentId`, with a limit of two to detect duplicate stored rows. An authorized miss returns no row. The repository validates ownership, canonical ID, activity ID, status, and revision when it decodes results.

Rules authorize managers using their current Firestore profile and the actual activity referenced by the enrollment. Active admins can read activity-scoped rosters for all schools. Active professors can read only rosters for their assigned school. The predicate ties authorization to the query's activity constraint, and unrestricted lists and missing activity references are denied. Authorization reads the activity and manager profile with existing catalog assignment validation. It uses no participant profile lookups. The existing owner-scoped enrollment rules still apply to the two eligible student roles.

### Participant privacy

The former roster read callables used the Admin SDK to project live display names from private user profiles. Firestore Rules authorize whole documents, so Android reads the optional `participantDisplayName` from the enrollment instead. Signup and reactivation may copy it only from the caller's current profile. The existing local add-participant callable attaches the same snapshot after verifying the target profile. This metadata addition leaves the callable transaction and authorization intact. Cancellation and completion preserve the snapshot. The roster reads participation data and the snapshot without adding access to user emails, phone numbers, or profiles. The snapshot is a display label and can become stale if a profile is renamed. Older records without a snapshot use the existing unavailable-name label. No data backfill is part of the release.

### Indexes

The existing local roster composite is `activityId ASC, updatedAt DESC`; Firestore supplies the descending document-ID tie-breaker. It is the only new cloud index needed. The exact participant query merges its two single-field equality indexes. [Firestore index merging](https://firebase.google.com/docs/firestore/query-data/index-overview#taking_advantage_of_index_merging)

Run the roster Rules suite against a disposable emulator. Set `SPARK_CLOUD_ENROLLMENT_RULES=1` to test the scoped cloud policy.

```sh
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark05 "npm --prefix functions/test/rules run test:enrollment-roster"
```

### Verification

| Check | Result |
| --- | --- |
| Local Firestore Rules | 59 passed across roster, enrollment, activity, identity, and forum suites. |
| Exact scoped cloud Rules | 29 passed across roster and all enrollment suites. |
| Roster authorization | The emulator confirmed both manager roles' school boundaries, empty and historical rosters, stable pages, denial of unbounded and cross-school queries, and denial of private-profile reads. SPARK-05 roster queries used the activity constraint. SPARK-06 adds canonical document reads for scoped removal transactions. |
| Android | Debug, release, and instrumentation APKs assembled. All 126 JVM tests and 4 emulator instrumentation tests passed. Debug lint reported 0 errors and 25 warnings. |
| Backend | 31 Node unit tests and 11 callable emulator tests passed. Android used the existing exact-email lookup and roster add/remove callables in its roster verification. |

### Cloud release

The scoped Rules and roster index were deployed to `a-sta-sad-dev` (project number `1055832708339`) after verifying that billing was disabled and checking the previous enrollment release. Ruleset `67ce3d8f-65c6-4f31-afd7-4d6df9d9038b` was published on 2026-12-04 at 15:26 UTC. The live Rules matched the tested source and an unauthenticated enrollment list returned HTTP 403. SPARK-06 verified the owner index `CICAgOjXh4EK` and roster index `CICAgJiUpoMK` were both `READY`.

The prior scoped ruleset was `064c8a6c-ed1f-429b-a008-a512945ef3e5`. It predates both roster queries and the optional signup name snapshot. A full rollback to that ruleset requires a matching older client for direct signup.

## SPARK-06 · Manager roster removal

Android uses a Firestore transaction to read the authenticated manager profile, the selected activity, and the target's canonical enrollment. An active admin can remove participants across schools. An active professor can remove participants only from activities in their current assigned school. The transaction compares the exact enrollment revision. It rejects stale revisions and records that are already cancelled or completed. As in the callable, an active participant can be removed from a published, cancelled, or soft-removed activity. The participant's own current account status does not prevent a manager from releasing their reservation.

The atomic commit updates three documents:

| Document | Change |
| --- | --- |
| Canonical enrollment | Set `status = CANCELLED`, record `cancelledFromUpdatedAt` from the exact prior revision, add the fixed reason `Prijavu je otkazao organizator aktivnosti.`, and set a newer server `updatedAt`. Preserve ownership, creation time, the name snapshot, and any other history fields. |
| Parent activity | Decrement `reservedSeatCount` by one and set `updatedAt` to the same server request time. The previous count must be positive and within capacity. |
| `_rosterRemovals/{activityId}` | Write only the canonical `enrollmentId` and the same server `updatedAt`. There is one overwriteable record per activity. Client reads and deletion are denied. |

Rules tie each write to the paired post-write documents. The counter rule authorizes the current manager from their profile and the activity's stored school, validates the exact decrement, and checks the targeted enrollment before and after the write. The enrollment rule requires the same marker, the paired decrement, and the immutable-field allowlist. Only manager roles can write the marker or use the manager enrollment transition. Both still require an authorized activity decrement in the same commit. The marker prevents two different enrollment cancellations from sharing one seat decrement. Its private path keeps the target ID out of the activity visible to students. Manager document reads are limited to valid canonical enrollments for activities in scope. Student owner queries and roster pagination remain unchanged.

The SDK may retry contention and checks the original enrollment revision on every attempt. A concurrent cancellation or completion can win, leaving the other transition without a write. The roster rereads the activity and participant after an uncertain response and reconciles the result without resending the removal. Existing Serbian labels, confirmation, and pagination remain in place.

Run the local suite with a free emulator port. Set `SPARK_CLOUD_ENROLLMENT_RULES=1` to check the exact cloud policy.

```sh
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark06 "npm --prefix functions/test/rules run test:roster-removal"
```

### Verification

| Check | Result |
| --- | --- |
| Local Firestore Rules | 66 passed across removal, roster reads, enrollment, activity, identity, and forum suites. |
| Exact scoped cloud Rules | 36 passed across removal, roster reads, and all enrollment suites. |
| Concurrency | Two managers, self-cancellation, and completion each produced one winner per race. A delayed removal could not cancel a later re-enrollment. Concurrent signup and capacity edits left reservations within capacity. |
| Backend | 31 Node unit tests and 11 callable emulator tests passed. |
| Android | Debug, release, and instrumentation APKs assembled. All 127 JVM tests passed, including recovery from a lost removal response. Lint reported 0 errors and 25 warnings. |
| Android emulator | All 4 instrumentation tests passed. Roster coverage included same-school professor removal, cross-school denial, stale and duplicate removals, admin removal across schools, and correct seat counts. |

### Cloud release and rollback

The scoped Firestore Rules were deployed to `a-sta-sad-dev` (project number `1055832708339`). Ruleset `ed2dd97b-8564-4a40-91a7-a60b9a8f3a3b` was released on 2026-12-04 at 15:50 UTC. The live Rules match the exact emulator-tested file. Billing remains disabled, and the owner and roster indexes are both `READY`. Anonymous requests to list enrollments or removal markers returned HTTP 403. This release required no index changes.

Restore scoped ruleset `67ce3d8f-65c6-4f31-afd7-4d6df9d9038b` to roll back SPARK-06. It preserves roster queries and student enrollment workflows and closes direct manager removal. Existing enrollment history and private markers can be retained. A client on the prior release uses the local removal callable.

### Remaining callable dependencies

Participant addition and exact-email lookup remain local callables. The original removal callable serves as a regression baseline. Admin account management, catalog deletion, activity schedule writes, and forum answer writes still depend on local callables. Android retains its local emulator configuration.

## SPARK-07 · Roster addition and participant discovery

### Feasibility and authorization

The local lookup callable checks the manager's current profile and the activity's stored school, publication, and signup window. It normalizes the supplied address with trim and lowercase, reads the private `users` collection through the Admin SDK, verifies the matched profile is an active eligible participant, and returns only UID and display name. The local add callable independently rechecks the manager, activity and target before writing. The Android roster display-name snapshot cannot discover people who have never enrolled, and the verified roster query only exposes enrollments for activities in the manager's scope.

Firestore authorizes reads at document level. An email filter does not grant access to selected fields of a private profile. The scoped cloud Rules also deny user collection queries by admins. Local admin account management has a separate profile-list permission, which the roster must not repurpose. [Firestore field permissions](https://firebase.google.com/docs/firestore/security/rules-fields)

A get-only directory blocks collection listing. A manager could still compute fresh document keys for guessed addresses, even if those keys are hashes. Binding a self-published entry to the Firebase Auth UID, a verified Auth email, and the consistently normalized private profile email would prevent forged identities. It would still disclose whether a guessed address belongs to an eligible participant. Existing accounts are provisioned without automatic email verification, and the app has no email verification or per-activity discovery consent flow. A directory would also need to fail closed after a ban, role change, or managed deactivation by rechecking the live Firestore profile on every lookup and addition. Email changes would need to invalidate stale entries. A get-only read cannot consume a lookup allowance. A separate Rules-validated write could pace guesses per manager while still requiring a decision about who consents to discovery for each activity. [Firestore Rules and authentication](https://firebase.google.com/docs/firestore/security/rules-conditions) · [Firebase Auth email verification](https://firebase.google.com/docs/auth/android/manage-users)

The current email-only flow for existing accounts is **blocked for Spark migration**. A raw UID and a predictable email key provide no participant grant. Android keeps the working local lookup and add callables. This task adds no direct lookup or addition permissions to either Rules file.

### Smallest user-mediated alternative

Let an active eligible participant share a short-lived, randomly generated invitation code for one activity, then let the manager paste that code into the roster. Use at least 128 bits from a cryptographically secure generator. Rules would permit only the participant to issue or revoke their own grant and bind it to their Auth UID, the activity, and a server-bounded expiration. A direct lookup would require the exact unexpired code and a current active admin or same-school professor for that activity. Deny listing and keep the grant free of email, phone, and profile data. Limit the result to the participant UID and display name. Check the target's current profile again at redemption so a stale grant cannot admit a banned or ineligible account. This flow would work for existing eligible users through their current signed-in session, with a change to the manager's lookup input.

On redemption, the manager transaction would read the grant, manager, activity, and canonical enrollment. Rules would validate the target against its private profile, constrain the display-name snapshot to that profile, and require a fresh grant for the selected activity. Bind the grant consumption, the canonical enrollment creation or reactivation, and precisely one seat increment in the same commit. The SPARK-06 private marker pattern can give the activity Rule a path to the consumed grant and canonical enrollment without publishing either reference on the activity. The activity must be published and before its first term, with capacity available. Preserve the original `createdAt` on reactivation, refresh the server revision, and reject an active duplicate or completed record. Verify Rules document-access limits, last-seat contention, races with signup, removal and cancellation, stale grants, and read-before-retry recovery before releasing either operation. This is a proposed contract, with implementation and deployment pending a decision on the participant interaction.

If the manager must continue to enter an email, the alternative is a verified, per-activity opt-in directory with an explicit lookup budget per manager. Existing users would need a verification and consent flow before discovery. This option adds account lifecycle and abuse-control work beyond the invitation flow.

### Verification and cloud status

The roster Rules suite now verifies that exact-email filters for known and missing addresses cannot grant private profile reads to professors, students, or high-school students. It also verifies that the scoped cloud Rules deny the same queries by admins. The full regression passed 67 local Firestore Rules checks and 37 against the exact deployed policy. The fresh Android JVM run passed 127 tests. Debug, release, and instrumentation APK build targets succeeded. Lint reported 0 errors and 25 warnings. All 4 Android instrumentation tests passed, including the existing exact-email lookup and callable addition. The Node backend run passed 31 unit tests and 11 callable emulator tests.

For the exact-email privacy regression, run:

```sh
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark05 "npm --prefix functions/test/rules run test:enrollment-roster"
SPARK_CLOUD_ENROLLMENT_RULES=1 npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark05 "npm --prefix functions/test/rules run test:enrollment-roster"
```

The read-only audit verified `a-sta-sad-dev` (project number `1055832708339`), disabled billing, both enrollment indexes `READY`, and the existing SPARK-06 Ruleset `ed2dd97b-8564-4a40-91a7-a60b9a8f3a3b` matching the local scoped file. Anonymous enrollment listing returned HTTP 403. Nothing was deployed, so there is no SPARK-07 rollback target. Direct addition and lookup tests are blocked until a participant grant design is implemented. Exact-email lookup, addition, and the other pre-existing callable workflows remain local.

## SPARK-07B · Consent-based roster addition

An eligible student generates and copies a 32-character code from the activity details. Android uses 128 bits from `SecureRandom` and keeps the code in screen memory. The organizer enters the exact code and sees the consented display name before adding the participant. No email or profile directory is used.

`rosterInvitations/{code}` binds an activity, the authenticated participant UID, and their current display-name snapshot to a server creation timestamp and an expiry. The stored expiry must be in the future and at most ten minutes after the server receives the create. Android reserves five seconds of that window for small clock differences. Larger clock skew can shorten the window or reject creation. Rules use server time on both read and redemption. Listing is denied. The activity's stored school and current manager profile govern exact gets. A consumed code is unavailable for lookup or redemption. The original redeemer can still read their exact receipt while the code is live to reconcile an uncertain response. Expiry enforcement requires no cleanup or TTL service.

The Android transaction reads the manager, activity, invitation, and canonical enrollment if present. Rules recheck the target's current private profile and require an active, eligible role and the matching name snapshot. If the student changes their display name before redemption, they must issue a new code. Neither the transaction nor the roster reads the participant's private profile as a client.

| Atomic write | Rules invariant |
| --- | --- |
| Canonical enrollment | Create or reactivate an active enrollment for the code's exact activity and participant. Preserve the original `createdAt` on reactivation and assign a server revision. |
| Activity | Add exactly one reserved seat with a shared server timestamp. Before the write the activity must be published, before its first term, and below capacity. Other fields are preserved. |
| Invitation | Set the redemption timestamp and authenticated redeemer. The code must still be unused and unexpired. Keep all identity fields immutable. |
| `_rosterAdditions/{activityId}` | Write a private marker identifying the exact invitation and enrollment. Client reads and listing are denied. |

Rules use `getAfter()` to tie each operation to the others. Manager scope is evaluated on the activity write and target eligibility on invitation consumption. The enrollment and marker write check the same activity increment. The token requires a genuinely new or reactivated enrollment, so a second token cannot be consumed for an already-active record. A timed-out manager action reads the receipt and refreshes the activity and roster. The app does not automatically resend the write. An expired or inaccessible receipt leaves the result uncertain until the manager refreshes.

Run the isolated suite locally. Set `SPARK_CLOUD_ENROLLMENT_RULES=1` to test the exact staged cloud release.

```sh
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark07b "npm --prefix functions/test/rules run test:roster-invitations"
```

### Verification

| Check | Result |
| --- | --- |
| Local and exact scoped Firestore Rules | 73 local checks and 43 scoped checks passed, including consent, enrollment, roster, activity, identity, and forum regressions. |
| Consent and concurrency | Valid professor and admin redemptions passed, including profiles with school and program assignments. Forged ownership, expired and replayed tokens, missing coupled writes, enumeration, unauthorized managers and targets, and counter forgery were denied. The same-code, last-seat, and self-signup races each produced one successful enrollment. The concurrent removal and cancellation test preserved the correct seat count. |
| Android | Debug, release, and instrumentation APKs assembled. 128 JVM tests passed. All 4 emulator instrumentation tests passed, including code issuance, re-enrollment, fresh cross-school admin addition, and replay rejection. The JVM receipt test verifies that an uncertain response is reconciled without resending the write. Lint reported 0 errors and 21 warnings. |
| Backend regression | 31 Node unit tests and 11 callable emulator tests passed. |

### Cloud release

Only Firestore Rules were deployed to `a-sta-sad-dev` (project number `1055832708339`). Ruleset `b1bd19ba-a242-42c3-b6c2-9518ecb7250a` was published on 2026-12-07 at 12:27 UTC. The live source matches the emulator-tested file. Billing remains disabled and both existing enrollment indexes are `READY`. Anonymous enrollment, invitation, and addition-marker list requests returned HTTP 403. No index deployment or cloud data mutation was needed.

Restore ruleset `ed2dd97b-8564-4a40-91a7-a60b9a8f3a3b` to roll back invitation issuance and redemption while retaining previous enrollment and roster permissions. Already committed enrollment and reservation changes remain in place.

The former roster lookup and add callables remain only as local regression baselines. Admin account operations, catalog deletion, explicit activity schedules, and forum answer writes still use local callables. Android retains the emulator configuration.

## SPARK-08 · Direct forum answer writes

Android uses Firestore transactions for publishing, editing, and soft-removing answers. The repository derives the UID from Firebase Authentication and checks it against the current app session. The Rules verify the current Firestore profile, allow active students and professors to write, and require a published parent question. The existing public-in-thread author labels still require no reads of other users' profiles.

Publication keeps the existing client-generated UUID v4 as an idempotency key. A transaction sets the answer's author from Auth, starts with zero votes, and writes server timestamps. If the UUID has already committed, Android verifies the existing answer's author, question, status, and body before reporting success. Same-ID retries cannot publish a second answer.

Edits and removals pass the exact previous server revision, including nanoseconds. The write records it in `previousUpdatedAt` and sets `updatedAt` to server time. Editing changes only the body and revision fields. Removal sets `HIDDEN`, keeps the answer and its history, and clears `acceptedAnswerId` only when it points to the removed answer. An exact read of the removed record is available to its eligible author while the parent stays published, for receipt reconciliation. Published answer queries still exclude removed records. The Android SDK denied an exact-ID collection query for an absent answer. The repository now does a server document read and verifies that the parent is readable before treating a denied answer read as empty. The UI checks uncertain outcomes with server reads and never resends the mutation from the check action.

### Counter consistency

Publication and removal require three coupled writes: the answer, the question's `publishedAnswerCount` and audit fields, and a private `_answerChanges/{questionId}` marker. The marker holds exactly one answer ID, a delta of +1 or -1, and the current server timestamp. Rules verify the answer's expected before and after state and the corresponding bounded count change. A reusable or missing marker, unrelated field changes, standalone mutations, multiple count-affecting answers to one question in one batch, and changes to acceptance outside the required removal are denied. Android uses a server increment inside the transaction so overlapping publications use the latest count. Existing published counts and seeded answers require no migration. A count-changing operation uses at most eight document accesses for the answer, six for the question, and two for the marker before caching. The emulator suite exercises the professor path with both a school and program assignment. [Firestore Rules access limits](https://firebase.google.com/docs/firestore/security/rules-conditions#access_call_limits)

The scoped configuration includes the existing question feed indexes and both answer orderings. Question indexes cover published status, optional school and tag filters, and descending creation time. Answer indexes cover one published thread ordered by creation time or by upvotes then creation time. The default emulator index file already includes these definitions.

### Run locally

```sh
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark08 "npm --prefix functions/test/rules run test:answer-writes"
SPARK_CLOUD_ENROLLMENT_RULES=1 npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark08 "npm --prefix functions/test/rules run test:answer-writes"
```

For a manual smoke test, start the seeded Auth and Firestore emulators and use a student or professor account. Open a published question, publish an answer, edit it, then remove it. The displayed count rises once, stays unchanged on edit, then returns to its original value. Admin and high-school student accounts can read the thread.

The old answer callables remain for local regression testing. Admin account operations, reference-safe catalog deletion, and explicit activity schedule writes still use local callables. The next migration target is explicit activity schedule writes, preserving the shared enrollment cutoff and capacity.

### Verification

| Check | Result |
| --- | --- |
| Firestore Rules | 81 checks passed against the full local ruleset and 59 against the exact scoped cloud candidate. This includes the published forum queries, role and ownership denials, enrollment and roster regressions, forged counter changes, and multiple-answer batches with duplicate marker writes. |
| Concurrency | Concurrent distinct publications and same-ID retries left three visible answers and a count of three. Two concurrent removals produced one state change. Seeded accepted-answer removal cleared the reference and preserved the hidden history. |
| Android builds, JVM, and lint | Debug, release, and test APKs assembled. All 129 JVM tests passed. Lint found 0 errors and 24 warnings. The release APK contains the Firestore marker path and no local emulator origin or answer callable endpoint names. |
| Android emulator | All 20 tests passed on API 37, including seeded forum publication, concurrent same-ID writes, edit revisions, repeated removal, enrollment and roster regressions, and role navigation. |
| Local backend and seed | 31 backend unit tests, 11 callable emulator regressions, 14 privileged-account emulator checks, and five seed/activity fixture checks passed. |

The Android test catalog uses Espresso 3.7.0, which fixes API 37 navigation test startup. Two enrollment navigation tests now provide an explicit reservation count in their fixture. [AndroidX Test release notes](https://developer.android.com/jetpack/androidx/releases/test#espresso-370)

### Cloud release

Ruleset `6d492340-39c0-4915-b040-a3a798054270` was published to `a-sta-sad-dev` (project number `1055832708339`) on 2026-12-07 at 13:15 UTC. The active source matches the scoped emulator-tested source byte-for-byte. Billing is disabled. Anonymous lists of `questions`, `answers`, and `_answerChanges` returned HTTP 403. The release added six forum indexes and preserved the two existing enrollment indexes. At the last check, the enrollment indexes were `READY` and the six forum indexes were `CREATING`. Firestore reported the build operations as processing with no errors. Cloud indexed forum queries remain pending until the indexes reach `READY`.

The deployment used the scoped configuration only:

```sh
firebase deploy --only firestore:rules,firestore:indexes --project a-sta-sad-dev --config firebase/spark-enrollment/firebase.json --non-interactive
```

Restore Rules release `b1bd19ba-a242-42c3-b6c2-9518ecb7250a` to roll back cloud forum permissions while retaining SPARK-07B. Keep the additive indexes. Previously committed answer data and counts remain in place. Android still uses local emulators, and the scoped cloud rollout has no catalog read permissions for the forum's optional school picker.

## SPARK-09 · Direct activity scheduling

Android replaces the explicit schedule callable with a Firestore transaction. The Activity Edit screen and repository interface are unchanged. The transaction reads the current Auth user's profile and the activity, verifies active admin or school-scoped professor access, and compares the exact activity revision. It writes the sorted schedule, first and last bounds, and the previous revision as `schedulePreviousUpdatedAt`. Firestore provides the new `updatedAt`. On an uncertain result, Android reads the activity from the server and verifies the revision receipt and submitted schedule. If the result remains uncertain, the editor requires a reload before another write.

### Rules and schema

The public `timeSlots` array keeps the existing one-to-24-term format. Existing slot IDs, legacy single intervals, Firestore activity IDs, and enrollment references require no migration. The editor retains existing slot IDs on edit and assigns a UUID to a new term. The Rules check exact fields, valid ID shape and uniqueness, timestamp types, positive intervals, chronology, non-overlap across all segment boundaries, and matching first and last timestamps on the parent.

Checking all 24 entries in one Rules expression exceeded the emulator's expression limit. The atomic transaction writes three reusable, private documents at `activities/{activityId}/scheduleChecks/{first|middle|last}`. Each validates eight positions in the same proposed activity, sharing a unique ID list from the first check. All three checks must carry the current server request time and accompany a parent update whose previous revision equals the stored revision. The records are overwritten in place, with all client reads, standalone writes, and deletes denied. This requires four writes per schedule update and no new composite indexes. The schedule permission checks the existing manager profile and assignment and restricts changed parent fields to the schedule and its audit fields. [Firestore Rules limits](https://firebase.google.com/docs/rules/rules-behavior#security_rule_limits)

### Enrollment and concurrency

Published and cancelled activities can be rescheduled. Removed activities remain terminal. Consistent with PH4-01, authorized managers can change elapsed terms. The actual first start controls enrollment and the actual last end controls completion, both evaluated against server time. Existing active, cancelled, and completed enrollment records and shared capacity are preserved. Schedule updates and enrollment mutations contend on the same activity revision. A losing schedule transaction cannot overwrite a newer edit or counter change, and a signup racing an earlier first start cannot use the old cutoff.

### Verification commands

```sh
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark09 "npm --prefix functions/test/rules run test:activity-schedule"
SPARK_CLOUD_ENROLLMENT_RULES=1 npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark09 "npm --prefix functions/test/rules run test:activity-schedule"
./gradlew :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest
```

The original schedule callable, forum answer callables, and enrollment callables remain available for local regression. Admin account operations and reference-safe catalog deletion still rely on local callables. The next migration target is catalog deletion with a separately verified reference-safety design.

### Verification results

- All 90 full local Rules checks and 68 scoped Rules checks passed. The schedule suite exercised 24 terms, cross-school and malformed writes, stale revisions, and races between scheduling and enrollment. Roster redemption also passed on an activity with 24 terms.
- An initial scoped forum run hit an intermittent concurrent-publication receipt denial. The deployed baseline and candidate passed six head-to-head repetitions each, and the unchanged candidate suite passed three fresh reruns. There were no forum Rules changes.
- Debug, release, and instrumentation APK builds passed. All 129 JVM tests passed. Debug lint reported 0 errors and 24 warnings.
- All 22 Android tests passed on API 37. A separate schedule-only Android run passed with only Auth and Firestore running. It covered a 24-term schedule, stale revision checks, professor scope, cancelled activity edits, and the two student roles.
- All 31 backend unit tests and 11 callable regressions passed, including the original schedule callable.
- Before the migration, all six forum indexes and both enrollment indexes were `READY` on `a-sta-sad-dev`. All six forum query shapes returned HTTP 200 using the operator's read-only Firestore API access without changes to cloud data. Client authorization is covered by the emulator Rules suites.

### Cloud release

Ruleset `8615e2ed-d927-4c41-a518-fb5083c6674d` was published to `a-sta-sad-dev` (project number `1055832708339`) on 2026-12-07 at 16:47 UTC. The live Rules match the scoped emulator-tested source byte for byte. Only Rules were deployed. Billing is disabled, all eight existing indexes are `READY`, all six forum probes returned HTTP 200, and anonymous listing of schedule checks returned HTTP 403. Android debug still routes to local emulators. No cloud user or data changes were made.

```sh
firebase deploy --only firestore:rules --project a-sta-sad-dev --config firebase/spark-enrollment/firebase.json --non-interactive
```

Restore Ruleset `6d492340-39c0-4915-b040-a3a798054270` to roll back explicit schedule writes while retaining SPARK-08 permissions. Schedules already committed on the parent remain readable. Their eligibility bounds and current enrollment records remain in place. The private checks can remain stored and are denied by the older Rules.

## SPARK-10 · Reference-safe catalog archival

### Existing deletion paths

| Entity | Previous operation and permissions | Incoming references and new behavior |
| --- | --- | --- |
| School | The local `deleteCatalogEntry` callable required an enabled Auth account and an active Admin profile. It hard-deleted an existing unreferenced school. | The callable checked `schoolId` on users, programs, activities, and questions. Android now archives the same school document, retaining the links and historical name. |
| Program | The same callable hard-deleted an existing unreferenced program for an active Admin. | It checked `users.programId`. Android archives the program, retaining its original school link and historical details. |
| Activity | Admin or assigned-school professor soft-removal already sets terminal `REMOVED`. | The document, schedule, and enrollment rows remain. Signup and completion are denied for removed activities. An existing active enrollment can still be cancelled, and the existing roster policy continues to apply. |
| Term | Removal is an existing revision-checked schedule edit by an authorized manager and requires at least one remaining term. | No term-level enrollments exist. Activity capacity and attendance records remain activity-wide. |

### Security and consistency

Firestore Rules can inspect known document paths in a transaction but cannot run the callable's reverse-reference queries. Android does not attempt to infer whether a physical delete is safe. Terminal archival writes only `archivedAt`, `archivedFromUpdatedAt`, and `updatedAt`. Rules require server timestamps and the exact previous revision. Hard-delete and unarchive requests are denied. The local regression callable also refuses to hard-delete archived rows.

The repository captures a server revision at the start of the operation, rechecks the current administrator and target in a Firestore transaction, and keeps the expected revision fixed across automatic contention retries. A repeated request for an already archived row is a no-op. If the result is uncertain, Android checks the exact stored archive receipt from the server. It does not automatically send a new archive request.

Historical reads continue to resolve schools and programs by ID for the existing active roles. Android's active lists skip archived rows and hide programs under archived schools. Legacy rows are naturally active because they omit both archive fields. Lists walk ordered 25-document pages so archived rows do not consume the returned active page. This can read additional rows when many entries have been archived. No backfill is required. The existing local program index on `schoolId ASC, title ASC` is also included in the scoped cloud configuration for the program list.

New activities, programs, and questions verify the school's proposed post-write state with `getAfter()`. A simultaneous archive and new reference in the same batch is denied. A reference that commits first remains valid. Existing activities retain their scheduled terms, published status, and normal enrollment rules. The remaining local account callable rejects a new assignment to an archived school inside its transaction while allowing existing assignments to resolve. Client profile assignment writes remain denied. [Firestore cross-document Rules](https://firebase.google.com/docs/firestore/security/rules-conditions#access_other_documents)

### Verification commands

```sh
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark10 "npm --prefix functions/test/rules run test:catalog-archive"
SPARK_CLOUD_ENROLLMENT_RULES=1 npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-spark10 "npm --prefix functions/test/rules run test:catalog-archive"
./gradlew :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest
```

From the admin dashboard, open **Arhiviranje kataloga**. Choose a school or open its programs. Confirm the archive in the dialog. The active list refreshes after the operation. A stale or uncertain result asks the admin to reload before another request. The dialog uses the existing dashboard route and closes if the session loses Admin access. Admin account management and provisioning remain the production migration gap. The old hard-delete callable stays emulator-only for regression.

### Verification

- 99 full local and 77 scoped Firestore Rules checks passed. Coverage included archive authorization, protected fields and revisions, duplicate operations, new-reference races, historical enrollment and forum reads, and concurrent scheduling, signup, and roster removal.
- Scoped enrollment verification now checks that active participants can read historical school records while archive writes remain Admin-only. The existing forum concurrency test now checks durable answers and counts before explicitly retrying a missing stable ID when an emulator attempt returns an unconfirmed result. Forum production code and Rules were unchanged by that test adjustment.
- Debug, release, and test APKs assembled. All 131 JVM tests passed, including exact archive receipt validation. Debug lint reported zero errors and 24 warnings. A dropped network response was not injected over the wire.
- The catalog instrumentation passed using only Auth and Firestore. Backend verification passed 31 unit checks, 11 enrollment and forum callable checks, and 15 privileged-account callable checks.
- All 24 Android instrumentation tests passed on API 37. The new dashboard test verified cancelling confirmation, archiving a program and school, refreshing the active list, and closing the dialog on loss of Admin access.

### Cloud release and rollback

Ruleset `6508af46-34bb-468f-96b4-0fa24186f489` was published on 2026-12-07 at 22:26 UTC to verified project `a-sta-sad-dev` (project number `1055832708339`). The live source matched the tested scoped Rules byte for byte, billing remained disabled, all eight previous indexes stayed ready, and all six existing forum queries returned HTTP 200. Anonymous school and program lists returned HTTP 403. The scoped cloud policy adds catalog reads and archive updates. Ordinary catalog creation and edits remain in the full local ruleset.

The rollout also added the existing local `programs(schoolId ASC, title ASC)` index. The preflight cloud query for programs by school confirmed that the index was missing. Firebase finished building it. All nine indexes were `READY`, and both read-only catalog queries returned HTTP 200.

```sh
firebase deploy --only firestore:rules,firestore:indexes --project a-sta-sad-dev --config firebase/spark-enrollment/firebase.json --non-interactive
```

For rollback, restore Ruleset `8615e2ed-d927-4c41-a518-fb5083c6674d` and leave the additive program index in place. Archived documents and all references remain stored. The previous scoped Rules remove client access to the catalog again. Reverting Rules does not unarchive data.

### Changed files

- Android catalog data and contracts: `School.kt`, `Program.kt`, `SchoolRepository.kt`, `ProgramRepository.kt`, `CatalogFailure.kt`, `CatalogDocuments.kt`, `FirestoreCatalog.kt`, `FirebaseSchoolRepository.kt`, `FirebaseProgramRepository.kt`, and removed `CatalogDeleteCallable.kt`.
- Android UI and wiring: `CatalogArchiveDialog.kt`, `CatalogArchiveViewModel.kt`, `AdminDashboardScreen.kt`, `ActivityCreateViewModel.kt`, `AstaNavHost.kt`, `MainActivity.kt`, and `strings.xml`.
- Android tests: `CatalogDocumentsTest.kt`, `FirebaseCatalogEmulatorTest.kt`, and `RoleNavigationTest.kt`.
- Firebase and backend: `firestore.rules`, `firebase/spark-enrollment/firestore.rules`, `firebase/spark-enrollment/firestore.indexes.json`, `functions/src/privilegedAccounts.js`, `functions/test/privilegedRoles.test.js`, and `functions/test/rules/{catalogArchive.test.js,answerWrites.test.js,enrollmentWrites.test.js,package.json}`.
- Documentation: `docs/FIRESTORE_SCHEMA.md` and `docs/SPARK_MIGRATION.md`.

## SPARK-11 · Spark-compatible application account management

### Operation audit

| Operation | Earlier implementation | Spark implementation |
| --- | --- | --- |
| Create an Auth identity | Admin callable created a disabled account, provisioned its profile, then enabled Auth and offered a password reset. | The recipient signs up with their own email and password or signs into an existing Auth account. The administrator creates only a Firestore invitation. |
| Initial role and school | Callable validated the Admin and school and created `users/{uid}`. | A verified recipient redeems a trusted Admin invitation in a Firestore transaction. Rules initialize the exact invited role and school. |
| User lists and details | Firestore pagination plus a callable to read Auth and lifecycle status. | Admin-only Firestore reads keep document-ID pagination and the existing search and filters. App status is shown separately from unknown Auth account state. |
| Edit profile, role and school | Callable checked the exact revision, Admin role, school and program. | A Firestore transaction and Rules enforce the same revision and assignment boundaries for permitted fields on another user. |
| Ban or reactivate | Callable changed the profile status. | Firestore changes `ACTIVE` or `BANNED`, triggering the existing live session and navigation guard. |
| Permanent deactivation | Callable persisted the restriction and then disabled the Auth account. | Firestore records a terminal app deactivation and `BANNED` status, preserves the UID and history, and denies further protected access. The Auth account may still sign in. |
| Disable someone else's Auth account, revoke their sessions, or list Auth accounts | Privileged Auth API. | Outside the client workflow. Firestore cannot do these operations. [Firebase Admin session management](https://firebase.google.com/docs/auth/admin/manage-sessions) |

### Invitation and administration

1. As an active Admin, open **Upravljaj korisnicima → Kreiraj pozivnicu**. Select a role, the email address, and an active school when required. A 256-bit random code and its expiration are displayed as pending. Share the code privately with the recipient. The code is shown after issue and may be copied. A new invitation can be issued if the code is lost or expires.
2. With no session, select **Imam pozivnicu** to sign up. Existing accounts can sign in normally or request a password reset. An authenticated account with no profile sees the restricted invitation page. The user sends the Firebase verification email, opens it, and returns to activate the code. Android reloads the Auth user and forces an ID-token refresh before the transaction.
3. Firestore checks the exact code, a signed `email_verified == true` claim and matching case-normalized email, the invitation expiration using server time, the issuer's active Admin profile, and the assigned school's current state. The exact canonical UID gets one profile. The same transaction records consumption with the verified UID and server time. An existing profile cannot be replaced through this path. Invitation documents cannot be listed by a prospective recipient. The profile listener opens the assigned role's dashboard after the server confirms the profile.

A manager write pairs one target profile and a shared private `_accountAdmin/writes` revision witness. Rules require an active Admin changing another user, protect identity and creation fields, require the exact profile and witness revisions, and forbid reactivation of terminal app deactivation. The common witness serializes privileged writes, including cross-admin bans or demotions. This protects the last active Admin Firestore profile. It cannot guarantee that an Admin still controls their Auth credentials or prevent the holder from using Auth's own account lifecycle operations. An invitation's role and school are immutable. Archived schools are rejected for new assignments. Existing historical relationships remain valid, and old local lifecycle tombstones remain protected.

The live project has email/password enabled, a single account per email, client signup enabled, client self-deletion enabled, and a configured verification template. Those settings were inspected read-only. Public Auth signup can exist without a profile, but such an identity cannot open protected app routes or read protected Firestore data. Auth verification availability, quotas, and email delivery remain Firebase Auth concerns. No Auth-level disable or token-revocation status is inferred in the app. [Firebase Authentication users](https://firebase.google.com/docs/auth/users) · [Android FirebaseUser](https://firebase.google.com/docs/reference/android/com/google/firebase/auth/FirebaseUser)

### First cloud administrator

This is an operator-only procedure for a separately authorized setup window. No real Auth user or Firestore user profile was created or changed during SPARK-11.

1. In the Firebase Console, select `a-sta-sad-dev` and verify project number `1055832708339`, Spark billing-disabled status, and the default Firestore database. Confirm whether an active Admin profile already exists. If one does, use that account and the invitation workflow.
2. If none exists, designate a single trusted operator with existing project access. Coordinate the bootstrap so another operator is not provisioning a first account simultaneously. The operator selects a known, enabled Firebase Auth identity with a verified email. If it does not exist, in an authorized setup window the operator can create the intended identity in the Auth Console with a temporary password. The owner requests a password reset from **Imam pozivnicu**, sets their own password and signs in. On the restricted profile page they can request and open the email verification link before the operator confirms the Auth UID. No application data becomes accessible at that step.
3. In the Firestore Console, check the exact `users/{authUid}` path. If it already contains a profile, stop and reconcile it through an authorized operator review. Create the document for the selected UID with `displayName` and `email` as strings, the verified email, `role = ADMIN`, `status = ACTIVE`, and `createdAt` and `updatedAt` as timestamp fields set to the same current UTC time. Omit optional assignments and invitation or management fields. Never place credentials in the document or app.
4. Have the selected person sign in and verify the Admin dashboard. Document the bootstrap UID and timestamp in the project's private operator record. Invite and verify a second administrator to provide a recovery path. The public client has no bootstrap permission.

### Local verification commands

```sh
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only auth,firestore --project demo-asta-sad-spark11 "npm --prefix functions/test/rules run test:account-invitations"
SPARK_CLOUD_ENROLLMENT_RULES=1 npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only auth,firestore --project demo-asta-sad-spark11 "npm --prefix functions/test/rules run test:account-invitations"
./gradlew :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest
```

### Emulator smoke test

1. Start the emulator suite and seed the local Admin using the [emulator seed guide](EMULATOR_SEED.md). Open the debug app and sign in as the seeded Admin.
2. Create an invitation for a fictional recipient. Save the code privately, sign the Admin out, then register the new recipient via **Imam pozivnicu**. For an existing recipient, sign in with their current Auth account.
3. Request a verification email. Open the local action link printed by the Auth emulator, return to the app, and activate the invitation. Confirm the assigned dashboard and, for a professor, the assigned school.
4. Sign in as Admin to ban, reactivate, and permanently deactivate the disposable recipient. On a second emulator, confirm that any live session loses its protected navigation on ban and regains it on reactivation. Confirm that a permanently deactivated recipient can authenticate with Firebase but stays in the restricted screen.

### Runtime dependencies and rollout

The Android account-management path uses Firebase Auth and Firestore. Old Admin, catalog, enrollment and forum callables remain in the local regression suite. The callable exact-email and UID roster methods remain as local baseline methods. The current Android participant flow uses consent codes.

For rollback after profiles have been redeemed, freeze invitation creation, redemption, and guarded Admin mutations in the scoped Rules while retaining the SPARK-11 profile shape, Admin reads and the existing access checks. The previous Ruleset `6508af46-34bb-468f-96b4-0fa24186f489` predates the new optional profile fields and would reject those profiles. Reverting Rules never reverts profile data or lifts an app ban. Keep the existing indexes. Verify any rollback candidate in the emulator before deployment.

A final cloud integration task should compare the scoped cloud policy with the full local MVP policy, explicitly cover outstanding client permissions such as ordinary catalog creation and editing, and test all four roles on a separately authorized cloud smoke-test setup before enabling Android cloud mode.

### Verification on 2026-12-08

| Check | Result |
| --- | --- |
| Auth and Firestore Rules emulators | PASS. 105 checks across 14 full local suites and 83 across 12 suites against the scoped cloud candidate. The invitation suite used actual signups, OOB email verification, refreshed ID tokens, and an existing-account login. It covered invited roles, replay and expiry, malformed or mismatched claims, and protected reads. Concurrent role edits accepted one exact revision. Concurrent mutual Admin bans committed one change and preserved an active Admin. |
| Android builds, JVM tests and lint | PASS. Debug, release and instrumentation APK builds, 132 JVM tests, and `lintDebug` with zero errors and 24 warnings. Release artifact inspection found no debug emulator endpoints or private-key payloads. |
| Android API 37 instrumentation | PASS. All 25 tests passed. The invitation workflow also passed in a separate run with Auth and Firestore only. The seeded regression verified 40 Auth sign-ins and profiles and 84 fixture documents. |
| Backend regression | PASS. 31 Node unit checks, 11 callable workflow emulator checks and 15 privileged-account emulator checks. |
| Cloud Auth delivery and interactive four-role smoke test | BLOCKED for this run. These require a separately authorized real-account test. No cloud credentials, user records or data were changed. |

The scoped roster suite had two initial expectation failures. It previously assumed that scoped Admins could not inspect user profiles. The updated suite verifies the required Admin read and search permissions and retains all professor and student profile denials. Both Rules variants passed the rerun.

### Cloud deployment

Ruleset `f7d0e793-c39b-4801-801c-dd2d88370c55` was published on 2026-12-08 at 11:26 UTC to `a-sta-sad-dev` (project number `1055832708339`). The downloaded live source matched the tested scoped file byte for byte. Anonymous list requests for `users`, `accountInvitations` and `_accountAdmin` all returned HTTP 403. Billing remains disabled and all nine existing indexes are `READY`. The Firebase compiler reported one non-blocking unused-parameter warning. The release only published Rules. Android cloud mode remains disabled.

```sh
firebase deploy --only firestore:rules --project a-sta-sad-dev --config firebase/spark-enrollment/firebase.json --non-interactive
```

## SPARK-12 · Firebase Spark cloud APK

### Build and install

The cloud APK is `app/build/outputs/apk/cloudDebug/app-cloudDebug.apk`. It has application ID `rs.astasad.app` and targets the registered Android app `1:1055832708339:android:e80fdf444c7218b8099386` in `a-sta-sad-dev`. The build validates the local config's project, project number, App ID, package and API-key presence. Both Android variants use the same package. The named cloud Firebase app isolates its persisted Auth session and Firestore cache from the emulator Firebase app. Switch variants using a debug key that matches the installed APK or uninstall the installed variant first if signatures differ. Uninstalling clears local app state.

1. From **Project settings → Your apps** in Firebase Console, download the Android client configuration for the app above. Put the file at `app/src/cloudDebug/google-services.json`. This file is ignored by Git. If the verified config is already present under `app/src/debug/`, the same Android client config can be copied to `src/cloudDebug/`.
2. Use Android Studio's JDK and the Android SDK already specified by the project. Enable USB debugging and connect a device.

```sh
./gradlew :app:assembleCloudDebug
adb install -r app/build/outputs/apk/cloudDebug/app-cloudDebug.apk
adb shell am start -n rs.astasad.app/.MainActivity
```

Use `./gradlew :app:assembleDebug` for local development with the existing emulator setup. The cloud APK uses Firebase's HTTPS endpoints. The emulator Application class, cleartext network policy and local network permission are scoped to the emulator build. Both APKs use Firebase Auth and Firestore SDKs directly. The Android callable adapter was removed. The Node Functions code remains for emulator regression. The existing `release` build keeps its Firebase-disabled behavior. Use `cloudDebug` for this delivery.

### Four-role verification matrix

The permissions below describe the implemented Android operations checked against the scoped cloud candidate. They are subject to the live Firestore profile and status. Integration evidence is recorded separately.

| Workflow | Admin | Professor | Student | High-school student |
| --- | --- | --- | --- | --- |
| Sign in, sign out, recover password, redeem verified invitation | Own account | Own account | Own account | Own account |
| List and manage application accounts, issue invitations | Other users, all four roles | Denied | Denied | Denied |
| School and program list and historical lookup | Read | Read | Read | Read |
| School and program creation, editing and archival | Manage | Denied | Denied | Denied |
| Published activities and search | Read | Read | Read | Read |
| Activity create, edit, cancel, remove and non-published management lists | All schools | Own school | Denied | Denied |
| Activity terms and capacity changes | All schools | Own school | Denied | Denied |
| Own enrollment, cancellation and completion | Denied | Denied | Own enrollment | Own enrollment |
| Roster list, add with consent code and remove | All schools | Own school | Can issue own code | Can issue own code |
| Published forum questions and answers | Read | Read | Read | Read |
| Post a question | Denied | Denied | Denied | Allowed |
| Edit or remove a question | No Android workflow | No Android workflow | No Android workflow | No Android workflow |
| Publish, edit or remove an answer | Denied | Publish and manage own answer | Publish and manage own answer | Denied |
| Historical records | Manage status-scoped activities and view rosters | Own-school activity history and roster | Own enrollment history and permitted activity details | Own enrollment history and permitted activity details |

The scoped Rules intentionally omit the full local self-profile update permission since Android has no client workflow for it. Question edit, removal, accepted-answer changes, voting and reporting have no implemented Android workflow in this scope. Hidden question content and unpublished activity details remain protected. Own enrollment history stays readable even when cancelled or removed activity details are restricted. Active searches skip archived catalog entries, while permitted historical lookups resolve their IDs. Forum and activity text search still operate on loaded pages.

The eight added composite indexes cover activity status and optional school/type equality filters with ascending or descending `startsAt`. This includes published feed pages and the status-filtered manager list. Firestore's implicit document-ID ordering matches the Android cursor direction. The existing two enrollment, six forum and one program indexes are retained.

### First Admin and authorized smoke test

Follow the [first-administrator procedure](#first-cloud-administrator) above. A read-only aggregate found **zero** active Admin profiles in `a-sta-sad-dev` at audit time. Bootstrap therefore requires a separately authorized operator action for one verified, deliberately selected Auth UID. The public app has no first-user elevation path. The project's enabled email/password provider, signup and verification template were confirmed read-only. Delivery to real inboxes requires the account test below.

With authorization, use four dedicated inboxes and clearly labeled smoke-test records. Preserve existing cloud records and keep the test fixtures isolated by using a new school and activities created for the test. Avoid reusing passwords across accounts.

1. With local emulators stopped, bootstrap the designated Admin if still needed. Install the cloud APK on two devices and sign in as Admin on the first. Create and edit a test school and program. Create a professor invitation bound to the test school, a university-student invitation, and a high-school student invitation.
2. Register invitees on the second device, request real verification emails, follow the links and redeem each code. Verify the role dashboards. Try an incorrect code and an unverified redemption on the dedicated test accounts.
3. Create a future activity and a separate completed-time activity fixture under the test school using an authorized test setup. On the first activity, edit terms and capacity. With the professor verify roster reads, consent-code addition and removal, and denial for a separate school. Verify feed queries and detail reads on both devices without developer services.
4. With the student and high-school accounts, enroll and cancel the test enrollments, verify the seat count from the organizer device and complete an eligible past participation. Publish a question as the high-school account, then publish, edit, and remove answers as the student and professor.
5. Ban the test student while they are signed in on the second device. Verify protected access is lost and restored on reactivation. Archive the test catalog and activities where appropriate, and verify that authorized history remains. Record account and fixture IDs privately.

### Local checks

```sh
./gradlew :app:assembleCloudDebug :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug :app:lintCloudDebug :app:assembleDebugAndroidTest
SPARK_CLOUD_ENROLLMENT_RULES=1 firebase emulators:exec --only firestore --project demo-asta-sad-fb12 "npm --prefix functions/test/rules run test:activities"
SPARK_CLOUD_ENROLLMENT_RULES=1 firebase emulators:exec --only firestore --project demo-asta-sad-fb09 "npm --prefix functions/test/rules test"
SPARK_CLOUD_ENROLLMENT_RULES=1 firebase emulators:exec --only auth,firestore --project demo-asta-sad-spark11 "npm --prefix functions/test/rules run test:account-invitations"
```

To test the debug APK with the exact cloud Rules, copy the scoped Rules, indexes, and config into a temporary directory and add the Auth and Firestore emulator port settings from the root `firebase.json` to the temporary config. Start it with `firebase emulators:start --config <temporary-config> --only auth,firestore --project a-sta-sad-dev`, then run the [local seed command](EMULATOR_SEED.md). Install the ordinary debug variant and test the four seeded roles. Use the local emulator documentation for the generated password.

### Rollback

The previous live Ruleset is `f7d0e793-c39b-4801-801c-dd2d88370c55`. Its account-profile shape remains compatible with SPARK-12 records. Restore the previous verified scoped source if rollback is needed. Retain the additive indexes, all profiles and all business records. A Rules rollback removes the added cloud feature permissions and does not reverse committed writes. Distribute the emulator debug APK if the team needs to continue local testing during rollback.

### SPARK-12 verification and deployment

- **PASS** · Android cloud/debug/release APK assembly, 132 JVM tests and both lint targets. Lint reported zero errors, with 19 cloud warnings and 24 emulator-debug warnings. The cloud build rejected missing client config with setup instructions. The APK is debug-signed, has package `rs.astasad.app`, and contains neither emulator routing nor an Android callable adapter. Its SHA-256 is `426c5ab21df3d5582c9ebbf717d9e0df7858b3f04a67a7152da3404f14659c27`.
- **PASS** · 105 Firestore Rules checks across 14 full local suites, plus 105 checks across the same 14 suites using the exact cloud candidate. The emulator enrollment suite now verifies that permitted Admin/professor capacity changes cannot set reservation counters or bypass enrollment limits.
- **PASS** · Android instrumentation with only Auth and Firestore running and the exact cloud Rules loaded. The runner reported `OK (28 tests)`, including one configuration-specific test skipped by design because it uses an APK built without Firebase config. The live emulator cases verified all four role dashboards, activity and catalog CRUD, consent-code roster operations, enrollment, forum and invitation flows. The configured seed run verified 40 Auth sign-ins and matching profiles, plus 84 fixture documents.
- **PASS** · Cloud APK installed and reached the sign-in screen on API 37 with Firebase emulators stopped. The live Auth configuration endpoint returned HTTP 200 for the APK's Android app configuration. Cloud account sign-in and email delivery require the separately authorized smoke test.
- **PASS** · Only Firestore Rules and the eight additive activity indexes were deployed. Ruleset `3392731d-8c99-432d-b029-e37d35ae89f6` was released on 2026-12-08 at 12:05 UTC. The downloaded live source matches the tested candidate byte for byte. All 17 indexes are `READY` and the eight Android activity query shapes returned HTTP 200 in read-only cloud probes. Six existing forum queries and two catalog queries also returned HTTP 200. Billing remains disabled. Anonymous lists of activities, schools, programs, users and account invitations returned HTTP 403. The compiler reported one existing unused-parameter warning.
- **PASS** · 31 Node unit checks, 5 seed/activity fixture tests, 11 enrollment/schedule/forum callable regression checks, and 15 privileged callable regression checks. The two seed suites ran in separate fresh emulator sessions.
- **BLOCKED** · First Admin bootstrap and the four-role cloud smoke test are awaiting explicit authorization and dedicated account details. No real Auth users, application documents, billing or IAM settings were modified. The local test results and cloud configuration checks do not establish real inbox delivery or cloud role navigation.

## SPARK-13 · Controlled cloud bootstrap and demo QA

### Bootstrap boundary

The 2026-12-08 read-only audit verified `a-sta-sad-dev`, project number `1055832708339`, and the default Firestore database in `europe-west3`. Billing is disabled and no billing account is linked. The deployed Ruleset is still `3392731d-8c99-432d-b029-e37d35ae89f6` and all 17 indexes are ready. The active Admin profile count was zero. Email/password signup and the Firebase verification template are enabled.

Use the [first-Admin procedure](#first-cloud-administrator) only after explicit approval. A designated operator with existing console access checks that the active Admin count is still zero, verifies the intended enabled Auth account and its verified email, checks that `users/{authUid}` is absent, and creates just that profile. The operator records the result privately. Public Auth signup establishes an identity. Application privileges come from the canonical Firestore profile. The public profile-create Rule requires an unused invitation issued by a currently active Admin, a matching verified email, and atomic redemption tied to the caller's UID. The bootstrap uses the operator's existing console access while those same client Rules remain active. If the count or UID check changes, stop and reconcile before writing.

### Cloud operations submitted for approval

| Operation | Maximum authorized scope requested |
| --- | --- |
| Auth and bootstrap | Four designated test identities and one operator-created `ACTIVE ADMIN` profile for the verified Admin UID. Each inbox owner enters their own credentials and opens their own verification email on their device. |
| Invitations | Three Admin-issued invitations for Professor, Student and High-school student, followed by verified redemption to create their profiles. |
| Catalog and activity | Two `[SPARK-13 QA]` schools, one program at the primary school, and one activity at that school. The second school has no programs or activities and serves as the professor's cross-school control. Set capacity to two, with two short future terms and enough lead time for enrollment setup. Edit only the new test records and archive the catalog after acquiring evidence. |
| User administration | Reassign the test Professor temporarily to the control school, verify scope loss, and restore the original assignment. Change and restore the test Student's role, then ban and reactivate that same Student. |
| Enrollment and roster | Use the two canonical enrollment records for the single activity. Exercise student-generated consent, organizer redemption and removal, self-enrollment, cancellation, re-enrollment and completion. Finish both completions after the actual final term ends. |
| Forum | Publish one question as the High-school student and one answer as the Student. Edit and remove the same answer and observe the count. |

Use the label prefix on each shared record so testers can find it in a populated project. Suggested values for the approved fixtures are `[SPARK-13 QA] Škola`, `[SPARK-13 QA] Kontrolna škola`, `[SPARK-13 QA] Smer`, `[SPARK-13 QA] Radionica`, and `[SPARK-13 QA] Šta treba poneti na radionicu?`. Use a fictional city and location label in the schools and activity. Keep the prefix during edits. Capture generated document IDs in the private operator record as each write succeeds.

Keep local emulators stopped for this run. Use two devices or separate Android sessions with the [CloudDebug APK](#build-and-install). Never put passwords, invitation codes, or verification links in the shared evidence. Limit writes to the approved test identities and labeled records. Leave the test Admin and the labeled history intact. Test owners may record timestamps, role, workflow, result, and redacted screenshots in the agreed private location.

### Test sequence and evidence

1. **Admin.** Sign in on device A, confirm the Admin dashboard and the user list, and create the two schools and primary program. Issue the three invitations. Create the activity with capacity two, add the terms, and confirm the published detail loads independently on device B.
2. **All invitees.** Record each real verification email delivery and successful redemption separately. Confirm the three dashboards. Check an unverified or wrong-code redemption before using the valid code. A configured template, emulator link or sign-in screen does not confirm real delivery.
3. **Professor and Student.** Check the professor's primary-school management list and roster. As the Student, search for the labeled activity and generate its consent code. As Professor, redeem it and verify the reserved count increases to one. Remove the Student and verify it returns to zero. Temporarily reassign the Professor to the control school and verify management/roster access is lost while the published activity remains readable. Record a separate server permission denial only if an actual request from the test Professor receives it. Restore the primary-school assignment.
4. **Student and High-school student.** Each enrolls, cancels with a note, and re-enrolls before the first term starts. Observe full capacity at two reservations. Wait until the final term ends, then complete each enrollment and confirm there are still two historical reservations. Check the unauthorized high-school management controls and capture any actual permission denial separately.
5. **Forum and user management.** Publish the question as the High-school student. Create, edit, and remove its one answer as the Student while the other device verifies the answer count. Change the Student's role and restore it, then ban and reactivate the Student while their session is open. Check dashboard transitions and protected-data access. Archive the test program and schools last and confirm historical references still resolve where permitted.

Bans govern Firestore and app access. Firebase Auth credentials can remain usable. Forum question editing and removal have no Android workflow. The scoped app preserves own enrollment history even when the linked activity's details are no longer readable by that role.

### Teammate setup and evidence status

Use the Console's Android client config for `a-sta-sad-dev` and `rs.astasad.app`. Save it as ignored `app/src/cloudDebug/google-services.json`. On a device with USB debugging enabled, install the supplied APK or rebuild it with the existing project toolchain:

```sh
./gradlew :app:assembleCloudDebug
adb install -r app/build/outputs/apk/cloudDebug/app-cloudDebug.apk
adb shell am start -n rs.astasad.app/.MainActivity
```

The exact APK path is `app/build/outputs/apk/cloudDebug/app-cloudDebug.apk`. Share the same signed file with both testers. If an existing APK has a different signature, use a clean test device or get the tester's approval before uninstalling the old app and clearing its local state.

| Real cloud check | Status before approval |
| --- | --- |
| Project identity, Spark billing disabled, deployed Rules source, and all 17 indexes | PASS |
| CloudDebug launch with emulator ports closed | PASS, reached the sign-in screen |
| Signed-out permission denials | PASS, eight protected collections returned HTTP 403 |
| First Admin bootstrap and Admin workflows | BLOCKED, awaiting approval and the designated account |
| Professor login, school scope and roster workflow | BLOCKED, awaiting approved invitation and inbox verification |
| Student login, enrollment and forum answer workflow | BLOCKED, awaiting approved invitation and inbox verification |
| High-school login, enrollment and question workflow | BLOCKED, awaiting approved invitation and inbox verification |
| Real email delivery, signed-in data sharing and historical record checks | BLOCKED, awaiting approved test accounts and device interaction |

The build SHA-256 is `426c5ab21df3d5582c9ebbf717d9e0df7858b3f04a67a7152da3404f14659c27`. Cloud, debug and release builds succeeded. All 132 JVM tests passed. Cloud and emulator lint found zero errors, with 19 and 24 warnings respectively. The APK inspection verified the registered Firebase app ID and found no Firebase emulator endpoints, Android callable adapter, or private-key payloads.

The scoped emulator suites passed 49 checks including the new empty-database test. In that test, the first and only verified Auth identity cannot write its own Admin profile or issue itself an invitation. The full local Rules version passed the same bootstrap test as part of its seven-check invitation suite. Android instrumentation used the exact deployed Rules with Auth and Firestore only. The full run recorded 26 passes, one configuration-specific skip and one timeout waiting for the Admin activity-save banner. The timed-out scenario passed twice in isolated UI replays. No product code or deployed Firebase configuration changed in this task.

### Approved first-Admin execution

The designated Firebase Auth account was confirmed enabled and email-verified against the live Auth API. Its profile was absent and the active Admin count was zero. Using existing operator access, Firestore accepted one create-only write for that UID with `role = ADMIN`, `status = ACTIVE`, and paired server timestamps. A fresh read confirmed the profile and exactly one active Admin. No invitation was used for the first Admin. Billing remained disabled. Record the UID privately.

The CloudDebug instance displayed the Admin dashboard with the Firebase emulator ports closed. Through its catalog UI, the Admin created the primary test school, the cross-school control school, and the primary school's program. Independent cloud reads confirmed one document per labeled fixture. The role-specific inbox verification and invitation redemption steps were still pending at this point.

CloudDebug also showed the labeled Admin in the live user list. Through the signed-in app, the Admin published one labeled activity under the primary school and saved a second term. A separate cloud read confirmed one activity with capacity two and two saved terms. The fixture currently has terms on 9 December 2026 at 15:00–15:05 and 15:10–15:15 in Serbia. Refresh the fixture's future schedule if onboarding runs past its enrollment cutoff, and wait until the actual last term ends before testing completion.

### Professor cloud recheck

The live project still returned zero `PROFESSOR` profiles and zero Professor invitations when queried by role. The primary school, control school, program, and the published activity were still present. The connected Android device showed the Admin's invitation creation form, and its installed APK matched the signed CloudDebug artifact byte for byte. Local Firebase ports 8080, 9099 and 5001 were closed. The Professor dashboard, activity and roster access, and cross-school behavior remain blocked until a live Professor profile is identified or its invitation redemption is completed. No fixture or cloud configuration changes were made in this recheck.
