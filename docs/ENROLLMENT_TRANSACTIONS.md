# Enrollment transactions and history

The local Functions emulator exposes authenticated Firebase callables for enrollment mutations and caller-only reads. Firebase Auth supplies the participant UID. Every attempt reads the current Firestore profile, activity, and canonical enrollment inside one transaction. The backend ignores claims for role assignment. Android uses owner-scoped Firestore reads and direct transactions for student signup, self-cancellation, and self-completion. The original self-service callables remain available for local regression tests. Android reads the roster and removes participants through Firestore. Exact-email lookup and participant addition continue through the local Functions emulator. Rules deny standalone counter writes. Direct completion changes the enrollment and retains its reserved seat. [Direct Firestore contract](SPARK_MIGRATION.md)

## Callable contracts

Use the normal Firebase callable envelope `{"data":{...}}` and a Firebase Auth ID token. Send only the fields shown. The canonical ID stays `v1.<base64url(activityId)>.<base64url(authUid)>` with exact UTF-8 input and unpadded base64url encoding.

| Callable | Data | Success |
| --- | --- | --- |
| `getOwnEnrollment` | `{activityId}` | Local regression read returns `{enrollment: null}` for a missing canonical record, or the caller's enrollment with both audit timestamps. |
| `listOwnEnrollments` | `{}` or `{after: {id, updatedAt}}` | Local regression read returns `{enrollments: [...], hasMore}` with up to 25 caller-owned records, ordered by descending `updatedAt` and ID. Use the last returned record as the next cursor. |
| `enrollInActivity` | `{activityId}` | Creates or reactivates the caller's enrollment as `ACTIVE` and reserves one seat. Already-active enrollment returns `ALREADY_ENROLLED`. |
| `cancelEnrollment` | `{activityId, reason, revision}` | Changes the caller's `ACTIVE` enrollment to `CANCELLED`, stores the reason, and releases one seat. Already-cancelled enrollment is a no-op. |
| `completeEnrollment` | `{activityId, revision, note?}` | Changes the caller's `ACTIVE` enrollment to `COMPLETED` at or after the end of the published activity. Stores a supplied note and retains the seat. Already-completed enrollment is a no-op. |

A mutation result contains `{enrollmentId, activityId, status, changed}`. `changed` is false for a successful no-op. Neither no-op changes the stored text, timestamps, or counter. The cancellation reason is trimmed and must contain 1 to 1,000 characters. A completion comment is optional. Nonblank comments are trimmed and limited to 1,000 characters.

For cancellation and completion, pass `revision: {seconds, nanoseconds}` from the observed enrollment's `updatedAt`. Compare and preserve exact precision. A stale request for a later active enrollment returns `STALE_ENROLLMENT`, so retrying an earlier cancellation cannot release a reactivated seat. The success response acknowledges the committed transition and contains no revision. Read results include the canonical ID, activity ID, caller UID, status, timestamps as `{seconds, nanoseconds}`, and the caller’s optional notes. Android uses these timestamps for revision checks and reconciles uncertain writes by reading the caller’s record. If an enroll response is lost, look up the canonical record before issuing a fresh enrollment request, particularly if an intervening cancellation is possible.

| Callable status | Stable `error.details` values |
| --- | --- |
| `UNAUTHENTICATED`, `PERMISSION_DENIED` | Missing Auth, or an ineligible, missing, banned, or malformed current profile. |
| `INVALID_ARGUMENT` | `INVALID_NOTE` for missing/invalid note text. Request shape, document ID, and revision errors use the callable status. |
| `NOT_FOUND` | `ACTIVITY_MISSING`, `ENROLLMENT_MISSING` |
| `ALREADY_EXISTS` | `ALREADY_ENROLLED` |
| `RESOURCE_EXHAUSTED` | `ACTIVITY_FULL` |
| `ABORTED` | `TRANSACTION_CONFLICT` when Firestore exhausts its retries. Refresh before retrying. |
| `FAILED_PRECONDITION` | `ACTIVITY_UNPUBLISHED`, `ACTIVITY_STARTED`, `ACTIVITY_ONGOING`, `ENROLLMENT_CLOSED`, `STALE_ENROLLMENT`, `INVALID_ACTIVITY`, `INVALID_ENROLLMENT` |

## Authorization and lifecycle

- Active `STUDENT` and `HIGHSCHOOL_STUDENT` profiles may use self-service. This follows FB-04's finalized role matrix and the FB-05 fixtures. Older backlog wording listed only `STUDENT`.
- Initial enrollment and re-enrollment close at `startsAt`, including an activity that is already in progress. This matches the published feed's open-seat policy and the schema's existing reactivation cutoff. Enrolling always requires `PUBLISHED`.
- A still-active enrollment can be cancelled after the start, end, cancellation, or soft removal of the activity. Cancellation permits seat release while keeping the activity and enrollment documents. Completion requires `PUBLISHED` and server time at or after `endsAt`.
- Each changed document receives a Firestore server timestamp. Reopening a cancelled enrollment preserves its ID and `createdAt` and clears its previous notes as specified by FB-04. The current document stores the latest lifecycle state. A full audit trail across repeated enrollment cycles would require a separate history mechanism.
- The activity counter represents active plus completed enrollments. The transaction validates its stored range and rejects contradictory canonical records. Server writers must preserve this invariant. A backfill or repair for legacy drift belongs to an operator task. The activity read serializes against FB-12 capacity, date, and status updates. The trusted clock is checked after the transaction reads, on every retry.
## ACT-08 roster contracts

Use the same authenticated callable envelope. The backend checks an active administrator or an active professor assigned to the activity’s school inside every roster transaction. It checks the target’s active student or high-school student profile independently before adding them.

| Callable | Data | Result |
| --- | --- | --- |
| `listActivityParticipants` | `{activityId, after?}` | `{participants, hasMore}` with up to 25 rows. Each row contains the enrollment and permitted display name. Cursor fields are the last enrollment’s `id` and `updatedAt`. |
| `getActivityParticipant` | `{activityId, studentId}` | `{participant: row}` or `{participant: null}`. Used to reconcile a timed-out write. |
| `lookupActivityParticipant` | `{activityId, email}` | `{participant: {studentId, displayName}}` or `{participant: null}` for missing, ambiguous, or ineligible matches. Requires an exact address and an open published activity. |
| `addActivityParticipant` | `{activityId, studentId}` | Standard mutation result. Creates or reactivates one canonical enrollment and reserves one seat. |
| `removeActivityParticipant` | `{activityId, studentId, revision}` | Standard mutation result. Cancels an active enrollment, stores an organizer cancellation note, and releases one seat. Cancelled requests are idempotent and completed records are terminal. |

The roster includes cancelled and completed rows for participation history. Android reads the participant UID and an optional display-name snapshot from the enrollment. The old roster read callables still return the live display-name projection for local regression tests. Neither representation includes profile email or phone. The local roster write callables retain the FB-13 status and counter transaction for regression. Android roster removal uses the same status and counter semantics through Firestore Rules. Capacity changes reuse the existing FB-12 activity edit transaction and its optimistic activity revision. It rereads the activity and permissions before updating capacity, so a concurrent enrollment can force an edit to reload or fail. Reservation counters remain backend-managed.

The cancellation note identifies the organizer action. A durable per-action audit trail with the specific manager UID remains future work.

## Verify locally

From the repository root with Node.js 22 and a JDK available, install the existing dependencies and run the unit tests:

```sh
npm ci --prefix functions --ignore-scripts
npm --prefix functions run test:enrollments
node --test functions/test/accountManagement.test.js
```

Stop any local Firebase processes on the configured ports before starting these isolated suites. The transaction suite loads FB-05 data with a disposable generated password, exercises the callable HTTP boundary concurrently, and checks direct client write denial:

```sh
npm exec --yes --package=firebase-tools -- firebase emulators:exec \
  --only auth,firestore,functions --project demo-asta-sad-fb13 \
  "npm --prefix functions run test:enrollments:emulator"

npm install --prefix functions/test/rules --no-package-lock --ignore-scripts
npm exec --yes --package=firebase-tools -- firebase emulators:exec \
  --only firestore --project demo-asta-sad-fb12 \
  "npm --prefix functions/test/rules run test:activities"
```

All callable endpoints require the existing loopback Auth and Firestore emulator configuration. [Local backend setup](PRIVILEGED_ROLES.md#start-the-local-services)

### Verify Android enrollment

Start the Auth, Firestore, and Functions emulators with project `a-sta-sad-dev`, then seed the session and run the Android debug build. [Start the local services](PRIVILEGED_ROLES.md#start-the-local-services) · [Seed the running emulators](EMULATOR_SEED.md#seed-or-verify-already-running-emulators)

1. Sign in with a seeded admin and create a disposable activity that starts at least an hour in the future and has two seats. Use its details to confirm there is no enrollment action on the admin session.
2. Sign in as `fb05-student-01@example.invalid`. Open the activity from **Aktivnosti**, tap **Prijavi se**, and check that **Prijavljeni ste** appears and the available count decreases to one. Return to the feed, reopen the details, and confirm the existing enrollment is restored.
3. Repeat as `fb05-highschool-01@example.invalid`. The activity now has zero available seats. Sign in as a different eligible seeded account and check for the full-state message. A professor sees the activity details without a self-enrollment action.
4. To verify the repository against the same seeded session on an attached Android emulator, run:

   ```sh
   ./gradlew :app:connectedDebugAndroidTest \
     -Pandroid.testInstrumentationRunnerArguments.class=rs.astasad.app.data.repository.firebase.FirebaseEnrollmentEmulatorTest \
     -Pandroid.testInstrumentationRunnerArguments.fb14EnrollmentEmulator=true \
     "-Pandroid.testInstrumentationRunnerArguments.fb14SeedPassword=$FB05_EMULATOR_PASSWORD"
   ```

On a write timeout, Activity Details refreshes the activity and reads the caller's enrollment. An unresolved result offers **Proveri stanje prijave**, which performs reads. After another successful check confirms no active enrollment and available capacity, a user can explicitly submit again. The Firestore signup transaction and Security Rules enforce capacity during concurrent requests. Release shows the Firebase configuration state in this baseline. The local debug setup above uses the emulators. [Spark migration scope](SPARK_ARCHITECTURE.md). ACT-07 adds **Profil → Moje prijave** for both eligible student roles. **Učitaj još** advances the cursor, and **Osveži prijave** restarts from the first page. Activity names, schedules, and school names come through existing permitted reads. An unpublished or missing activity has a restricted details screen for its owner. The screen shows the enrollment and still permits cancellation of an active enrollment when the trusted backend can resolve its activity.

### Verify cancellation and completion

1. With the seeded student signed in, open **Profil → Moje prijave** and choose an active enrollment. Verify the activity title, schedule, school, and status for a published activity.
2. Tap **Otkaži prijavu**. Verify confirmation is disabled until you enter a reason. Confirm and check **Prijava je otkazana**, the saved reason, and one additional free seat. Use Back and verify that the list row updates.
3. Enroll in a second activity before it starts. Verify **Označi kao završeno** is unavailable while the activity is pending. In a separate admin session, edit the activity to a schedule that has already ended and keep it published. Reopen the enrollment, mark it complete, and leave the comment empty. Verify **Učešće je završeno** and an unchanged reserved count.
4. Where two sessions use the same participant account, open the same enrollment in both. Cancel and re-enroll from the first session while the activity is open. Confirm cancellation in the second session using its old revision. It should ask you to check the current state, and the newer enrollment should retain its seat.
5. Repeat with a seeded high-school student. Verify the history entry is absent in admin and professor profiles. For a cancelled or removed activity with a retained active enrollment, open its enrollment from history and verify the restricted view supports cancellation without revealing the activity's protected fields.

### Verify the roster

1. In a seeded local session, sign in as `fb05-professor-01@example.invalid`. From the professor dashboard choose **Upravljaj aktivnostima**, open an upcoming activity for `fb05-school-01`, and tap **Upravljaj učesnicima**. Use an activity with a free seat, or create a disposable one.
2. Enter `fb05-highschool-01@example.invalid` or another eligible seeded address that is currently absent from the roster. Confirm **Pronađi učesnika** shows only the participant’s name, then press **Dodaj učesnika**. Check the roster and reserved count.
3. Try lowering capacity below the reservation count and verify the edit is blocked. Save a valid capacity, then confirm **Ukloni učesnika** on an active row. Check that one seat returns and the cancelled row remains visible. Back from the roster refreshes the activity details.
4. Open another school’s activity from the shared feed as the professor and verify the roster action is absent. Repeat as an admin to verify authorized cross-school access, then check that both student roles have no roster action. The isolated emulator suite exercises direct callable denials and a concurrent removal and self-cancellation.
