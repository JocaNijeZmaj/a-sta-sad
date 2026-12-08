import assert from 'node:assert/strict';
import { randomBytes, randomUUID } from 'node:crypto';
import test from 'node:test';
import { FieldValue, Timestamp } from 'firebase-admin/firestore';
import { firstAdminUid } from '../scripts/emulator-fixtures.js';
import { seedEmulator } from '../scripts/seed-emulator.js';
import { localAdminSdk } from '../src/adminSdk.js';
import { enrollmentOperations } from '../src/enrollments.js';
import { pairId } from '../src/pairId.js';

const projectId = 'demo-asta-sad-fb13';
const authOrigin = 'http://127.0.0.1:9099';
const functionsOrigin = `http://127.0.0.1:5001/${projectId}/us-central1`;
const dbPath = `projects/${projectId}/databases/(default)`;
const firestoreOrigin = `http://127.0.0.1:8080/v1/${dbPath}`;
const student = 'fb05-student-01';
const highschool = 'fb05-highschool-01';
const professor = 'fb05-professor-01';
const admin = 'fb05-admin-01';

async function post(url, data, token) {
  const response = await fetch(url, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: JSON.stringify(data),
    redirect: 'error',
    signal: AbortSignal.timeout(30_000),
  });
  return { status: response.status, body: await response.json() };
}

async function signIn(uid, password) {
  const login = await post(`${authOrigin}/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=fb13-local`, {
    email: `${uid}@example.invalid`, password, returnSecureToken: true,
  });
  assert.equal(login.status, 200, `Local Auth sign-in failed for ${uid}`);
  assert.equal(login.body.localId, uid);
  return login.body.idToken;
}

function call(name, token, data) {
  return post(`${functionsOrigin}/${name}`, { data }, token);
}

function failure(response, status, code, detail) {
  assert.equal(response.status, status);
  assert.equal(response.body.error?.status, code);
  if (detail) assert.equal(response.body.error?.details, detail);
}

function changeDocument(token, path, fields) {
  const mask = Object.keys(fields);
  return post(`${firestoreOrigin}/documents:commit`, {
    writes: [{
      update: { name: `${dbPath}/documents/${path}`, fields },
      updateMask: { fieldPaths: mask },
      updateTransforms: [{ fieldPath: 'updatedAt', setToServerValue: 'REQUEST_TIME' }],
    }],
  }, token);
}

function revision(document) {
  const { seconds, nanoseconds } = document.get('updatedAt');
  return { seconds, nanoseconds };
}

test('FB-13 callable transactions with the isolated Firebase Emulator Suite', { timeout: 150_000 }, async (suite) => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId);
  const { auth, db } = localAdminSdk(projectId);
  const activities = db.collection('activities');
  const users = db.collection('users');
  const enrollments = db.collection('enrollments');
  assert.ok((await activities.limit(1).get()).empty, 'Start with fresh isolated emulator data.');
  const password = randomBytes(16).toString('hex');
  const seeded = await seedEmulator({ projectId, bootstrapUid: firstAdminUid, password });
  assert.equal(seeded.users, 40);
  assert.equal((await enrollments.get()).size, 45);

  const tokens = new Map(await Promise.all([student, highschool, professor, admin].map(async (uid) => [uid, await signIn(uid, password)])));
  const invoke = (name, uid, data) => call(name, tokens.get(uid), data);
  const seededActivity = (await activities.doc('fb05-activity-04').get()).data();
  const row = (activityId, uid) => enrollments.doc(pairId(activityId, uid));
  const ms = (minutes) => Timestamp.fromMillis(Date.now() + minutes * 60_000);
  async function newActivity(id, overrides = {}) {
    const ref = activities.doc(id);
    await ref.create({
      ...seededActivity, startsAt: ms(60), endsAt: ms(120), capacity: 1, reservedSeatCount: 0,
      createdAt: FieldValue.serverTimestamp(), updatedAt: FieldValue.serverTimestamp(), ...overrides,
    });
    return ref;
  }

  await suite.test('unauthenticated, missing, banned and wrong-role callers cannot write, even with custom claims', async () => {
    const activity = await newActivity('auth-guards');
    const data = { activityId: activity.id };
    failure(await call('enrollInActivity', undefined, data), 401, 'UNAUTHENTICATED');
    failure(await invoke('enrollInActivity', admin, data), 403, 'PERMISSION_DENIED');
    await auth.setCustomUserClaims(professor, { role: 'STUDENT' });
    tokens.set(professor, await signIn(professor, password));
    failure(await invoke('enrollInActivity', professor, data), 403, 'PERMISSION_DENIED');

    const missing = 'fb13-no-profile';
    await auth.createUser({ uid: missing, email: `${missing}@example.invalid`, password });
    failure(await call('enrollInActivity', await signIn(missing, password), data), 403, 'PERMISSION_DENIED');

    await users.doc(student).update({ status: 'BANNED', updatedAt: FieldValue.serverTimestamp() });
    failure(await invoke('enrollInActivity', student, data), 403, 'PERMISSION_DENIED');
    await users.doc(student).update({ status: 'ACTIVE', updatedAt: FieldValue.serverTimestamp() });

    failure(await invoke('enrollInActivity', student, { ...data, studentId: highschool }), 400, 'INVALID_ARGUMENT');
    assert.equal((await activity.get()).get('reservedSeatCount'), 0);
  });

  await suite.test('last-seat race, duplicate enrollment, cancellation and safe reactivation', async () => {
    const activity = await newActivity('last-seat');
    const data = { activityId: activity.id };
    const [first, second] = await Promise.all([
      invoke('enrollInActivity', student, data), invoke('enrollInActivity', highschool, data),
    ]);
    assert.deepEqual([first.status, second.status].sort(), [200, 429]);
    const [winner, other, outcome, rejected] = first.status === 200
      ? [student, highschool, first, second] : [highschool, student, second, first];
    assert.equal(outcome.body.result.enrollmentId, pairId(activity.id, winner));
    failure(rejected, 429, 'RESOURCE_EXHAUSTED', 'ACTIVITY_FULL');
    failure(await invoke('enrollInActivity', winner, data), 409, 'ALREADY_EXISTS', 'ALREADY_ENROLLED');
    assert.equal((await activity.get()).get('reservedSeatCount'), 1);
    assert.equal((await row(activity.id, other).get()).exists, false);
    const original = await row(activity.id, winner).get();
    const cancellation = { ...data, reason: ' Promena rasporeda. ', revision: revision(original) };
    failure(await invoke('cancelEnrollment', winner, { ...cancellation, reason: ' ' }), 400, 'INVALID_ARGUMENT', 'INVALID_NOTE');
    failure(await invoke('cancelEnrollment', other, cancellation), 404, 'NOT_FOUND', 'ENROLLMENT_MISSING');
    const cancellations = await Promise.all([
      invoke('cancelEnrollment', winner, cancellation), invoke('cancelEnrollment', winner, cancellation),
    ]);
    assert.deepEqual(cancellations.map(({ body }) => body.result?.changed).sort(), [false, true]);
    assert.equal((await activity.get()).get('reservedSeatCount'), 0);
    const cancelled = await row(activity.id, winner).get();
    assert.equal(cancelled.get('cancellationReason'), 'Promena rasporeda.');
    assert.ok(cancelled.get('createdAt').isEqual(original.get('createdAt')));

    assert.equal((await invoke('enrollInActivity', winner, data)).status, 200);
    const restored = await row(activity.id, winner).get();
    assert.equal(restored.get('status'), 'ACTIVE');
    assert.equal(restored.get('cancellationReason'), undefined);
    assert.ok(restored.get('createdAt').isEqual(original.get('createdAt')));
    failure(await invoke('cancelEnrollment', winner, cancellation), 400, 'FAILED_PRECONDITION', 'STALE_ENROLLMENT');
    assert.equal((await activity.get()).get('reservedSeatCount'), 1);
  });

  await suite.test('own lookup and list preserve revision and never expose another participant', async () => {
    const activity = await newActivity('owner-reads');
    const data = { activityId: activity.id };
    assert.equal((await invoke('enrollInActivity', student, data)).status, 200);
    const first = await invoke('getOwnEnrollment', student, data);
    assert.equal(first.status, 200);
    const stored = await row(activity.id, student).get();
    assert.deepEqual(first.body.result.enrollment.updatedAt, revision(stored));
    assert.equal(first.body.result.enrollment.studentId, student);
    const other = await invoke('getOwnEnrollment', highschool, data);
    assert.deepEqual(other.body.result, { enrollment: null });
    const studentList = await invoke('listOwnEnrollments', student, {});
    assert.equal(studentList.status, 200);
    assert.ok(studentList.body.result.enrollments.some(({ id }) => id === stored.id));
    assert.ok(studentList.body.result.enrollments.every(({ studentId }) => studentId === student));
    failure(await invoke('getOwnEnrollment', highschool, { ...data, studentId: student }), 400, 'INVALID_ARGUMENT');
    failure(await invoke('getOwnEnrollment', professor, data), 403, 'PERMISSION_DENIED');
    failure(await call('getOwnEnrollment', undefined, data), 401, 'UNAUTHENTICATED');
  });

  await suite.test('ACT-07 pages over owner-scoped records with tied revisions', async () => {
    const audit = Timestamp.fromMillis(1_800_000_000_000);
    const batch = db.batch();
    for (let i = 0; i < 27; i++) {
      const activityId = `act07-list-${i}`;
      batch.create(row(activityId, student), {
        activityId, studentId: student, status: 'CANCELLED', createdAt: audit, updatedAt: audit,
      });
    }
    await batch.commit();
    const first = (await invoke('listOwnEnrollments', student, {})).body.result;
    assert.equal(first.enrollments.length, 25);
    assert.equal(first.hasMore, true);
    const { id, updatedAt } = first.enrollments.at(-1);
    const next = (await invoke('listOwnEnrollments', student, { after: { id, updatedAt } })).body.result;
    const all = [...first.enrollments, ...next.enrollments];
    assert.equal(new Set(all.map((item) => item.id)).size, all.length);
    assert.equal(all.filter((item) => item.activityId.startsWith('act07-list-')).length, 27);
    assert.ok(all.every((item) => item.studentId === student));
    failure(await invoke('listOwnEnrollments', highschool, { after: { id, updatedAt } }), 400, 'INVALID_ARGUMENT');
  });

  await suite.test('completion retains its seat and blocks invalid times, statuses and notes', async () => {
    const activity = await newActivity('completion');
    const data = { activityId: activity.id };
    assert.equal((await invoke('enrollInActivity', highschool, data)).status, 200);
    const original = await row(activity.id, highschool).get();
    const completion = { ...data, note: 'Utisci sa radionice.', revision: revision(original) };
    failure(await invoke('completeEnrollment', highschool, completion), 400, 'FAILED_PRECONDITION', 'ACTIVITY_ONGOING');

    await activity.update({ startsAt: ms(-120), endsAt: ms(-60), updatedAt: FieldValue.serverTimestamp() });
    failure(await invoke('enrollInActivity', student, data), 400, 'FAILED_PRECONDITION', 'ACTIVITY_STARTED');
    failure(await invoke('completeEnrollment', highschool, { ...completion, note: 'a'.repeat(1001) }), 400, 'INVALID_ARGUMENT', 'INVALID_NOTE');
    const { note: _note, ...withoutNote } = completion;
    assert.equal((await invoke('completeEnrollment', highschool, withoutNote)).body.result?.status, 'COMPLETED');
    const complete = await row(activity.id, highschool).get();
    assert.equal(complete.get('completionNote'), undefined);
    assert.ok(complete.get('createdAt').isEqual(original.get('createdAt')));
    assert.equal((await activity.get()).get('reservedSeatCount'), 1);
    assert.equal((await invoke('completeEnrollment', highschool, completion)).body.result?.changed, false);

    for (const status of ['CANCELLED', 'REMOVED']) {
      const unpublished = await newActivity(`fixture-${status.toLowerCase()}`, { status });
      failure(await invoke('enrollInActivity', student, { activityId: unpublished.id }),
        400, 'FAILED_PRECONDITION', 'ACTIVITY_UNPUBLISHED');
    }
  });

  await suite.test('enrollment serializes with FB-12 capacity and status edits, while raw writes are denied', async () => {
    const capacity = await newActivity('capacity-edit', { capacity: 2 });
    assert.equal((await invoke('enrollInActivity', student, { activityId: capacity.id })).status, 200);
    const [apply, edit] = await Promise.all([
      invoke('enrollInActivity', highschool, { activityId: capacity.id }),
      changeDocument(tokens.get(admin), capacity.path, { capacity: { integerValue: '1' } }),
    ]);
    const updated = (await capacity.get()).data();
    if (apply.status === 200) {
      assert.equal(edit.status, 403);
      assert.equal(updated.reservedSeatCount, 2);
      assert.equal(updated.capacity, 2);
    } else {
      failure(apply, 429, 'RESOURCE_EXHAUSTED', 'ACTIVITY_FULL');
      assert.equal(edit.status, 200);
      assert.equal(updated.reservedSeatCount, 1);
      assert.equal(updated.capacity, 1);
    }

    const status = await newActivity('status-edit');
    const [enrolled, cancelled] = await Promise.all([
      invoke('enrollInActivity', student, { activityId: status.id }),
      changeDocument(tokens.get(admin), status.path, { status: { stringValue: 'CANCELLED' } }),
    ]);
    assert.equal(cancelled.status, 200);
    if (enrolled.status !== 200) failure(enrolled, 400, 'FAILED_PRECONDITION', 'ACTIVITY_UNPUBLISHED');
    const stored = (await status.get()).data();
    assert.equal(stored.status, 'CANCELLED');
    assert.equal(stored.reservedSeatCount, enrolled.status === 200 ? 1 : 0);

    const enrollment = row(capacity.id, student);
    assert.equal((await changeDocument(tokens.get(student), enrollment.path, { status: { stringValue: 'CANCELLED' } })).status, 403);
    assert.equal((await changeDocument(tokens.get(admin), capacity.path, { reservedSeatCount: { integerValue: '0' } })).status, 403);
    assert.equal((await enrollment.get()).get('status'), 'ACTIVE');
    assert.equal((await capacity.get()).get('reservedSeatCount'), updated.reservedSeatCount);
  });

  await suite.test('ACT-08 scoped roster, capacity race and shared cancellation work over authenticated callables', async () => {
    const own = await newActivity('act08-own', { schoolId: 'fb05-school-01', capacity: 2 });
    const other = await newActivity('act08-other', { schoolId: 'fb05-school-02' });
    const payload = (activity) => ({ activityId: activity.id });
    for (const uid of [student, highschool, professor]) {
      failure(await invoke('listActivityParticipants', uid, payload(other)), 403, 'PERMISSION_DENIED');
      failure(await invoke('addActivityParticipant', uid, { ...payload(other), studentId: student }), 403, 'PERMISSION_DENIED');
    }
    assert.equal((await invoke('listActivityParticipants', admin, payload(other))).status, 200);
    assert.equal((await invoke('addActivityParticipant', admin, { ...payload(other), studentId: student })).status, 200);

    const lookup = await invoke('lookupActivityParticipant', professor, {
      ...payload(own), email: `${student}@example.invalid`,
    });
    assert.equal(lookup.status, 200);
    assert.equal(lookup.body.result.participant.studentId, student);
    assert.deepEqual(Object.keys(lookup.body.result.participant).sort(), ['displayName', 'studentId']);
    failure(await invoke('addActivityParticipant', professor, { ...payload(own), studentId: admin }),
      403, 'PERMISSION_DENIED', 'INELIGIBLE_PARTICIPANT');

    assert.equal((await invoke('addActivityParticipant', professor, { ...payload(own), studentId: student })).status, 200);
    failure(await invoke('addActivityParticipant', professor, { ...payload(own), studentId: student }),
      409, 'ALREADY_EXISTS', 'ALREADY_ENROLLED');
    const [add, edit] = await Promise.all([
      invoke('addActivityParticipant', professor, { ...payload(own), studentId: highschool }),
      changeDocument(tokens.get(professor), own.path, { capacity: { integerValue: '1' } }),
    ]);
    const contents = (await own.get()).data();
    if (add.status === 200) {
      assert.equal(edit.status, 403);
      assert.equal(contents.capacity, 2);
      assert.equal(contents.reservedSeatCount, 2);
    } else {
      failure(add, 429, 'RESOURCE_EXHAUSTED', 'ACTIVITY_FULL');
      assert.equal(edit.status, 200);
      assert.equal(contents.capacity, 1);
      assert.equal(contents.reservedSeatCount, 1);
    }

    const roster = await invoke('listActivityParticipants', professor, payload(own));
    assert.equal(roster.status, 200);
    assert.equal(roster.body.result.participants.length, contents.reservedSeatCount);
    const original = await row(own.id, student).get();
    const target = { ...payload(own), studentId: student, revision: revision(original) };
    const matched = await invoke('getActivityParticipant', professor, { ...payload(own), studentId: student });
    assert.deepEqual(matched.body.result.participant.enrollment.updatedAt, target.revision);
    const results = await Promise.all([
      invoke('removeActivityParticipant', professor, target),
      invoke('cancelEnrollment', student, { ...payload(own), reason: 'Promena rasporeda', revision: target.revision }),
    ]);
    assert.deepEqual(results.map(({ body }) => body.result?.changed).sort(), [false, true]);
    assert.equal((await own.get()).get('reservedSeatCount'), contents.reservedSeatCount - 1);
    const cancelled = await row(own.id, student).get();
    assert.equal(cancelled.get('status'), 'CANCELLED');
    assert.ok(cancelled.get('createdAt').isEqual(original.get('createdAt')));
    assert.equal((await invoke('removeActivityParticipant', professor, target)).body.result?.changed, false);
  });

  await suite.test('PH4-01 schedule CRUD preserves an existing activity enrollment and rejects cross-school edits', async () => {
    const activity = await newActivity('ph4-01-terms', { schoolId: 'fb05-school-01', capacity: 2 });
    const activityId = activity.id;
    assert.equal((await invoke('enrollInActivity', student, { activityId })).status, 200);
    const before = await activity.get();
    const originalEnrollment = (await row(activityId, student).get()).data();
    const wire = (value) => ({ seconds: value.seconds, nanoseconds: value.nanoseconds });
    const legacy = { id: 'legacy', startsAt: wire(before.get('startsAt')), endsAt: wire(before.get('endsAt')) };
    const later = { id: 'second', startsAt: { ...legacy.endsAt, seconds: legacy.endsAt.seconds + 600 },
      endsAt: { ...legacy.endsAt, seconds: legacy.endsAt.seconds + 3600 } };
    const input = { activityId, revision: revision(before), slots: [legacy, later] };
    for (const uid of [student, highschool]) {
      failure(await invoke('updateActivitySchedule', uid, input), 403, 'PERMISSION_DENIED');
    }
    const other = await newActivity('ph4-01-other', { schoolId: 'fb05-school-02' });
    failure(await invoke('updateActivitySchedule', professor, {
      ...input, activityId: other.id, revision: revision(await other.get()),
    }), 403, 'PERMISSION_DENIED');
    assert.equal((await invoke('updateActivitySchedule', admin, input)).status, 200);
    const added = await activity.get();
    assert.equal(added.get('timeSlots').length, 2);
    assert.deepEqual(wire(added.get('endsAt')), later.endsAt);
    assert.equal((await changeDocument(tokens.get(admin), activity.path, {
      endsAt: { timestampValue: '2099-01-02T00:00:00Z' },
    })).status, 403);

    const edited = { ...later, endsAt: { ...later.endsAt, seconds: later.endsAt.seconds + 120 } };
    assert.equal((await invoke('updateActivitySchedule', professor, {
      ...input, revision: revision(added), slots: [legacy, edited],
    })).status, 200);
    const changed = await activity.get();
    assert.deepEqual(wire(changed.get('endsAt')), edited.endsAt);
    assert.equal(changed.get('timeSlots')[1].id, later.id);
    assert.equal((await invoke('updateActivitySchedule', admin, {
      ...input, revision: revision(changed), slots: [legacy],
    })).status, 200);
    const removed = await activity.get();
    assert.equal(removed.get('timeSlots').length, 1);
    assert.deepEqual(wire(removed.get('endsAt')), legacy.endsAt);
    assert.equal(removed.get('reservedSeatCount'), 1);
    assert.deepEqual((await row(activityId, student).get()).data(), originalEnrollment);
  });

  await suite.test('FOR-04 callables serialize publication and enforce owner edits and removal', async () => {
    const question = db.collection('questions').doc('fb05-question-01');
    const before = (await question.get()).get('publishedAnswerCount');
    const answerId = randomUUID();
    const secondId = randomUUID();
    const payload = { questionId: question.id, answerId, body: 'Odgovor sa emulatora.' };
    for (const uid of [admin, highschool]) {
      failure(await invoke('publishAnswer', uid, payload), 403, 'PERMISSION_DENIED');
    }
    failure(await call('publishAnswer', undefined, payload), 401, 'UNAUTHENTICATED');
    failure(await invoke('publishAnswer', student, { ...payload, authorId: professor }), 400, 'INVALID_ARGUMENT');
    failure(await invoke('publishAnswer', student, { ...payload, body: '   ' }), 400, 'INVALID_ARGUMENT');
    const publications = await Promise.all([
      invoke('publishAnswer', student, payload), invoke('publishAnswer', student, payload),
      invoke('publishAnswer', professor, { ...payload, answerId: secondId }),
    ]);
    assert.ok(publications.every((result) => result.status === 200));
    assert.equal((await question.get()).get('publishedAnswerCount'), before + 2);
    const ref = db.collection('answers').doc(answerId);
    const created = await ref.get();
    assert.equal(created.get('authorId'), student);
    assert.equal(created.get('upvoteCount'), 0);
    assert.ok(created.get('createdAt').isEqual(created.get('updatedAt')));

    const edit = { answerId, revision: revision(created), body: 'Izmenjen odgovor sa emulatora.' };
    failure(await invoke('editOwnAnswer', professor, edit), 403, 'PERMISSION_DENIED');
    assert.equal((await invoke('editOwnAnswer', student, edit)).status, 200);
    const edited = await ref.get();
    assert.equal(edited.get('body'), edit.body);
    assert.ok(edited.get('createdAt').isEqual(created.get('createdAt')));
    failure(await invoke('removeOwnAnswer', student, { answerId, revision: revision(created) }),
      400, 'FAILED_PRECONDITION', 'ANSWER_CONFLICT');
    const removal = { answerId, revision: revision(edited) };
    assert.equal((await invoke('removeOwnAnswer', student, removal)).status, 200);
    assert.equal((await invoke('removeOwnAnswer', student, removal)).status, 200);
    assert.equal((await ref.get()).get('status'), 'HIDDEN');
    assert.equal((await question.get()).get('publishedAnswerCount'), before + 1);
  });

  await suite.test('an existing FB-05 canonical record can be reactivated without losing creation history', async () => {
    const activity = activities.doc('fb05-activity-04');
    const snapshot = await enrollments.where('activityId', '==', activity.id).get();
    const existing = snapshot.docs.find((document) => document.get('status') === 'CANCELLED');
    const uid = existing.get('studentId');
    const operations = enrollmentOperations(db, { now: () => Timestamp.fromDate(new Date('2026-12-08T00:00:00Z')) });
    const result = await operations.enroll(uid, { activityId: activity.id });
    assert.equal(result.enrollmentId, existing.id);
    const updated = await existing.ref.get();
    assert.equal(updated.get('status'), 'ACTIVE');
    assert.equal(updated.get('cancellationReason'), undefined);
    assert.ok(updated.get('createdAt').isEqual(existing.get('createdAt')));
    assert.equal((await activity.get()).get('reservedSeatCount'), 6);
    assert.equal((await enrollments.where('activityId', '==', activity.id).get()).size, snapshot.size);
  });
});
