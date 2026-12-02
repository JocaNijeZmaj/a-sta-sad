# FB-13 enrollment transactions

The local Functions emulator exposes three authenticated Firebase callables. Firebase Auth supplies the participant UID. Every attempt reads the current Firestore profile, activity, and canonical enrollment inside one transaction. The backend ignores claims for role assignment. The existing client Security Rules deny enrollment reads and writes and deny direct client changes to activity counters.

## Callable contracts

Use the normal Firebase callable envelope `{"data":{...}}` and a Firebase Auth ID token. Send only the fields shown. The canonical ID stays `v1.<base64url(activityId)>.<base64url(authUid)>` with exact UTF-8 input and unpadded base64url encoding.

| Callable | Data | Success |
| --- | --- | --- |
| `enrollInActivity` | `{activityId}` | Creates or reactivates the caller's enrollment as `ACTIVE` and reserves one seat. Already-active enrollment returns `ALREADY_ENROLLED`. |
| `cancelEnrollment` | `{activityId, reason, revision}` | Changes the caller's `ACTIVE` enrollment to `CANCELLED`, stores the reason, and releases one seat. Already-cancelled enrollment is a no-op. |
| `completeEnrollment` | `{activityId, note, revision}` | Changes the caller's `ACTIVE` enrollment to `COMPLETED` at or after the end of the published activity. Stores the note and retains the seat. Already-completed enrollment is a no-op. |

The result contains `{enrollmentId, activityId, status, changed}`. `changed` is false for a successful no-op. Neither no-op changes the stored text, timestamps, or counter. Text is trimmed and must contain 1 to 1,000 characters.

For cancellation and completion, pass `revision: {seconds, nanoseconds}` from the observed enrollment's `updatedAt`. Compare and preserve exact precision. A stale request for a later active enrollment returns `STALE_ENROLLMENT`, so retrying an earlier cancellation cannot release a reactivated seat. The success response acknowledges the committed transition and contains no revision. FB-14 needs authorized enrollment reads to supply revisions and reconcile an uncertain response. If an enroll response is lost, look up the canonical record before issuing a fresh enrollment request, particularly if an intervening cancellation is possible.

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
- ACT-08 needs separate trusted roster operations. An active admin may manage any school, and an active professor may manage only their assigned school. Read the actor profile, target profile, activity, canonical enrollment, and capacity state in the transaction. Check a target participant's eligibility independently for additions. Apply the same capacity and date gates to add/reactivate, and transition only an active enrollment to cancelled when removing a participant. Record a reason and the acting manager in the future audit design. Limit roster reads and participant details to the authorized school scope.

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
