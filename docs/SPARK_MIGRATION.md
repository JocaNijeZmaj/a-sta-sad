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
