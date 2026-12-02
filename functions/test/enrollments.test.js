import assert from 'node:assert/strict';
import test from 'node:test';
import { FieldValue, Timestamp } from 'firebase-admin/firestore';
import { fixtures } from '../scripts/emulator-fixtures.js';
import { saveActivitySchedule } from '../src/activitySchedule.js';
import { enrollmentOperations } from '../src/enrollments.js';
import { pairId } from '../src/pairId.js';

const stamp = (offset = 0) => new Timestamp(1_796_688_000 + offset, 0);
const audit = { createdAt: stamp(-10), updatedAt: stamp(-10) };
const profile = (role, extra = {}) => ({
  displayName: 'Fictional participant', email: 'student@example.invalid', role, status: 'ACTIVE', ...audit, ...extra,
});
const activity = (extra = {}) => ({
  schoolId: 'school-one', status: 'PUBLISHED', startsAt: stamp(10), endsAt: stamp(20), capacity: 1, reservedSeatCount: 0, ...audit, ...extra,
});
const request = { activityId: 'example' };
const enrollmentPath = (uid = 'student') => `enrollments/${pairId(request.activityId, uid)}`;
const activityPath = 'activities/example';
const revision = (timestamp) => ({ seconds: timestamp.seconds, nanoseconds: timestamp.nanoseconds });
const enrollments = () => new Map([
  ['users/student', profile('STUDENT')], ['users/highschool', profile('HIGHSCHOOL_STUDENT', { email: 'highschool@example.invalid' })],
  [activityPath, activity()],
]);

// An optimistic test store. Conflicting reads rerun the real transaction callback with fresh snapshots.
function setup(documents = enrollments()) {
  const versions = new Map();
  let nextVersion = 0;
  let currentTime = stamp();
  let onCommit;
  let retries = 0;
  const replace = (path, data) => {
    documents.set(path, data);
    versions.set(path, ++nextVersion);
  };
  const ref = (path) => ({ path });
  const buildQuery = (query) => ({
    orderBy: (field, direction) => buildQuery({ ...query, order: [...query.order, [field, direction]] }),
    startAfter: (time, id) => buildQuery({ ...query, after: { time, id } }),
    limit: (maximum) => ({ query: { ...query, maximum } }),
  });
  const db = {
    collection: (name) => ({
      doc: (id) => ref(`${name}/${id}`),
      where: (field, operator, uid) => buildQuery({ name, field, operator, uid, order: [] }),
    }),
    async runTransaction(callback) {
      for (let attempt = 0; attempt < 5; attempt++) {
        const reads = new Map();
        const writes = [];
        const get = async ({ path, query }) => {
          assert.equal(writes.length, 0, 'Firestore reads must precede writes.');
          if (query) {
            assert.equal(query.operator, '==');
            const snapshot = ([key, data]) => ({
              id: key.split('/')[1], data: () => data, get: (field) => data[field],
            });
            const matching = [...documents.entries()]
              .filter(([key, data]) => key.startsWith(`${query.name}/`) && data[query.field] === query.uid)
              .map(snapshot);
            if (query.field === 'email') {
              assert.equal(query.maximum, 2);
              return { docs: matching.slice(0, query.maximum) };
            }
            assert.ok(['studentId', 'activityId'].includes(query.field));
            assert.deepEqual([query.maximum, query.order[0], query.order[1][1]], [26, ['updatedAt', 'desc'], 'desc']);
            const docs = matching
              .sort((a, b) => {
                const aTime = a.data().updatedAt;
                const bTime = b.data().updatedAt;
                if (!aTime.isEqual(bTime)) return aTime < bTime ? 1 : -1;
                return a.id === b.id ? 0 : (a.id < b.id ? 1 : -1);
              })
              .filter(({ id, data }) => !query.after || data().updatedAt < query.after.time ||
                (data().updatedAt.isEqual(query.after.time) && id < query.after.id))
              .slice(0, query.maximum);
            return { docs };
          }
          reads.set(path, versions.get(path));
          const data = documents.get(path);
          return { id: path.split('/')[1], exists: data !== undefined, data: () => data };
        };
        const result = await callback({
          get,
          getAll: (...refs) => Promise.all(refs.map(get)),
          create: ({ path }, data) => writes.push({ path, data, create: true }),
          update: ({ path }, data) => writes.push({ path, data, create: false }),
        });
        if (onCommit) {
          const hook = onCommit;
          onCommit = undefined;
          hook();
        }
        if ([...reads].some(([path, version]) => versions.get(path) !== version)) {
          retries++;
          continue;
        }
        const committedAt = new Timestamp(currentTime.seconds, nextVersion + 1000);
        for (const { path, data, create } of writes) {
          assert.equal(documents.has(path), !create);
          const next = { ...documents.get(path) };
          for (const [key, value] of Object.entries(data)) {
            if (value?.isEqual?.(FieldValue.delete())) delete next[key];
            else next[key] = value?.isEqual?.(FieldValue.serverTimestamp()) ? committedAt : value;
          }
          replace(path, next);
        }
        return result;
      }
      throw new Error('Unexpected retry exhaustion');
    },
  };
  return {
    ...enrollmentOperations(db, { now: () => currentTime }),
    schedule: (uid, input) => saveActivitySchedule(db, uid, input),
    documents,
    replace,
    time: (value) => { currentTime = value; },
    beforeCommit: (hook) => { onCommit = hook; },
    retries: () => retries,
    seats: () => documents.get(activityPath).reservedSeatCount,
    enrollment: (uid) => documents.get(enrollmentPath(uid)),
    cancelData(uid = 'student', reason = '  Promena rasporeda.  ') {
      return { ...request, reason, revision: revision(documents.get(enrollmentPath(uid)).updatedAt) };
    },
    completeData(uid = 'student', note = 'Razgovor sa timom.') {
      return { ...request, note, revision: revision(documents.get(enrollmentPath(uid)).updatedAt) };
    },
  };
}

const rejects = (promise, code, details) =>
  assert.rejects(promise, details === undefined ? { code } : { code, details });

test('both eligible roles enroll under their canonical Auth UID without altering unrelated activity fields', async () => {
  for (const uid of ['student', 'highschool']) {
    const db = setup();
    const before = db.documents.get(activityPath);
    const result = await db.enroll(uid, request);
    assert.deepEqual(result, {
      enrollmentId: pairId('example', uid), activityId: 'example', status: 'ACTIVE', changed: true,
    });
    const row = db.enrollment(uid);
    assert.equal(row.studentId, uid);
    assert.equal(row.status, 'ACTIVE');
    assert.ok(row.createdAt.isEqual(row.updatedAt));
    assert.deepEqual(db.documents.get(activityPath), { ...before, reservedSeatCount: 1, updatedAt: row.updatedAt });
    await rejects(db.enroll(uid, request), 'already-exists', 'ALREADY_ENROLLED');
    await rejects(db.enroll(uid === 'student' ? 'highschool' : 'student', request), 'resource-exhausted', 'ACTIVITY_FULL');
    assert.equal(db.seats(), 1);
  }
});

test('same-user concurrent enrollment creates exactly one document and distinct callers cannot take the last seat twice', async () => {
  const duplicate = setup();
  const same = await Promise.allSettled([duplicate.enroll('student', request), duplicate.enroll('student', request)]);
  assert.equal(same.filter(({ status }) => status === 'fulfilled').length, 1);
  assert.equal(same.find(({ status }) => status === 'rejected').reason.details, 'ALREADY_ENROLLED');
  assert.equal(duplicate.seats(), 1);
  const db = setup();
  const attempts = await Promise.allSettled([db.enroll('student', request), db.enroll('highschool', request)]);
  assert.equal(attempts.filter(({ status }) => status === 'fulfilled').length, 1);
  assert.equal(attempts.find(({ status }) => status === 'rejected').reason.details, 'ACTIVITY_FULL');
  assert.equal(db.seats(), 1);
  assert.equal([...db.documents.keys()].filter((path) => path.startsWith('enrollments/')).length, 1);
  assert.equal(db.retries(), 1);
});

test('cancellation requires a reason and concurrent or repeated cancellation decrements exactly once', async () => {
  const db = setup();
  await db.enroll('student', request);
  const original = db.enrollment();
  await rejects(db.cancel('student', db.cancelData('student', '  ')), 'invalid-argument', 'INVALID_NOTE');
  await rejects(db.cancel('highschool', db.cancelData()), 'not-found', 'ENROLLMENT_MISSING');
  const data = db.cancelData();
  const responses = await Promise.all([db.cancel('student', data), db.cancel('student', data)]);
  assert.deepEqual(responses.map(({ changed }) => changed).sort(), [false, true]);
  const cancelled = db.enrollment();
  const parent = db.documents.get(activityPath);
  assert.equal(cancelled.status, 'CANCELLED');
  assert.equal(cancelled.cancellationReason, 'Promena rasporeda.');
  assert.ok(cancelled.createdAt.isEqual(original.createdAt));
  assert.equal(db.seats(), 0);
  assert.equal((await db.cancel('student', { ...data, reason: 'Another reason' })).changed, false);
  assert.equal(db.enrollment(), cancelled);
  assert.equal(db.documents.get(activityPath), parent);
});

test('reactivation reuses creation timestamp and a delayed cancellation cannot release its seat', async () => {
  const db = setup();
  await db.enroll('student', request);
  const original = db.enrollment();
  const cancelledRequest = db.cancelData();
  await db.cancel('student', cancelledRequest);
  await db.enroll('student', request);
  assert.equal(db.enrollment().status, 'ACTIVE');
  assert.equal(db.enrollment().cancellationReason, undefined);
  assert.ok(db.enrollment().createdAt.isEqual(original.createdAt));
  assert.equal(db.seats(), 1);
  await rejects(db.cancel('student', cancelledRequest), 'failed-precondition', 'STALE_ENROLLMENT');
  assert.equal(db.seats(), 1);
});

test('completion requires an active enrollment, published activity and end boundary, and retains capacity', async () => {
  const db = setup();
  await db.enroll('student', request);
  const data = db.completeData();
  const parent = db.documents.get(activityPath);
  db.time(stamp(19));
  await rejects(db.complete('student', data), 'failed-precondition', 'ACTIVITY_ONGOING');
  db.time(stamp(20));
  await rejects(db.complete('student', { ...data, note: 'a'.repeat(1001) }), 'invalid-argument', 'INVALID_NOTE');
  db.replace(activityPath, { ...parent, status: 'CANCELLED' });
  await rejects(db.complete('student', data), 'failed-precondition', 'ACTIVITY_UNPUBLISHED');
  db.replace(activityPath, parent);
  const original = db.enrollment();
  assert.equal((await db.complete('student', data)).status, 'COMPLETED');
  const completed = db.enrollment();
  assert.ok(completed.createdAt.isEqual(original.createdAt));
  assert.equal(completed.completionNote, data.note);
  assert.equal(db.seats(), 1);
  assert.equal(db.documents.get(activityPath), parent);
  assert.equal((await db.complete('student', data)).changed, false);
  assert.equal(db.enrollment(), completed);
  await rejects(db.cancel('student', db.cancelData()), 'failed-precondition', 'ENROLLMENT_CLOSED');
  await rejects(db.enroll('student', request), 'failed-precondition', 'ENROLLMENT_CLOSED');
});

test('optional completion comment may be absent and retains the seat and prior creation time', async () => {
  const db = setup();
  await db.enroll('student', request);
  const before = db.enrollment();
  db.time(stamp(20));
  const result = await db.complete('student', { ...request, revision: revision(before.updatedAt) });
  assert.equal(result.status, 'COMPLETED');
  assert.equal(db.enrollment().completionNote, undefined);
  assert.ok(db.enrollment().createdAt.isEqual(before.createdAt));
  assert.equal(db.seats(), 1);
  assert.equal((await db.complete('student', { ...request, note: ' ', revision: revision(before.updatedAt) })).changed, false);
});

test('authorization fails closed for missing, banned, malformed or unsubscribed roles and spoofed payloads', async () => {
  const db = setup();
  db.replace('users/admin', profile('ADMIN'));
  db.replace('users/professor', profile('PROFESSOR'));
  db.replace('users/banned', profile('HIGHSCHOOL_STUDENT', { status: 'BANNED' }));
  db.replace('users/invalid', profile('STUDENT', { updatedAt: null }));
  db.replace('users/unknown-assignment', profile('STUDENT', { schoolId: 'missing' }));
  db.replace('users/unknown-program', profile('STUDENT', { programId: 'missing' }));
  await rejects(db.enroll(null, request), 'unauthenticated');
  for (const uid of ['admin', 'professor', 'banned', 'invalid', 'missing', 'unknown-assignment', 'unknown-program']) {
    await rejects(db.enroll(uid, request), 'permission-denied');
  }
  for (const extra of [{ uid: 'other' }, { studentId: 'other' }, { role: 'STUDENT' }, { reservedSeatCount: 0 }]) {
    await rejects(db.enroll('student', { ...request, ...extra }), 'invalid-argument');
  }
  await rejects(db.enroll('student', { activityId: 'example/../../wrong' }), 'invalid-argument');
  assert.equal(db.seats(), 0);
});

test('enrollment closes at start, rejects unpublished events, and cancellation can still release a retained seat', async () => {
  const db = setup();
  for (const status of ['CANCELLED', 'REMOVED']) {
    db.replace(activityPath, activity({ status }));
    await rejects(db.enroll('student', request), 'failed-precondition', 'ACTIVITY_UNPUBLISHED');
  }
  db.replace(activityPath, activity());
  await db.enroll('student', request);
  const cancellation = db.cancelData();
  db.time(stamp(20));
  db.replace(activityPath, { ...db.documents.get(activityPath), status: 'REMOVED' });
  await db.cancel('student', cancellation);
  assert.equal(db.seats(), 0);
  db.replace(activityPath, activity());
  for (const time of [stamp(10), stamp(20)]) {
    db.time(time);
    await rejects(db.enroll('student', request), 'failed-precondition', 'ACTIVITY_STARTED');
  }
});

test('transaction retries revalidate concurrent activity, eligibility and clock changes', async () => {
  for (const [patch, details] of [
    [{ status: 'CANCELLED' }, 'ACTIVITY_UNPUBLISHED'],
    [{ capacity: 1 }, 'ACTIVITY_FULL'],
  ]) {
    const db = setup();
    const hasOneSeat = activity({ capacity: 2, reservedSeatCount: 1 });
    db.replace(activityPath, hasOneSeat);
    db.beforeCommit(() => db.replace(activityPath, { ...hasOneSeat, ...patch }));
    await rejects(db.enroll('student', request), details === 'ACTIVITY_FULL' ? 'resource-exhausted' : 'failed-precondition', details);
    assert.equal(db.enrollment(), undefined);
    assert.equal(db.seats(), 1);
  }
  const clock = setup();
  clock.beforeCommit(() => {
    clock.replace(activityPath, activity({ capacity: 2 }));
    clock.time(stamp(10));
  });
  await rejects(clock.enroll('student', request), 'failed-precondition', 'ACTIVITY_STARTED');
  const banned = setup();
  banned.beforeCommit(() => banned.replace('users/student', profile('STUDENT', { status: 'BANNED' })));
  await rejects(banned.enroll('student', request), 'permission-denied');
});

test('malformed counters and stored identity mismatch fail without repair writes', async () => {
  const db = setup();
  for (const reservedSeatCount of [undefined, -1, 1.5, 2]) {
    db.replace(activityPath, activity({ reservedSeatCount }));
    await rejects(db.enroll('student', request), 'failed-precondition', 'INVALID_ACTIVITY');
  }
  db.replace(activityPath, activity({ reservedSeatCount: 1 }));
  db.replace(enrollmentPath(), { ...audit, ...request, studentId: 'someone-else', status: 'ACTIVE' });
  await rejects(db.cancel('student', db.cancelData()), 'failed-precondition', 'INVALID_ENROLLMENT');
  assert.equal(db.seats(), 1);
  assert.equal(db.enrollment().studentId, 'someone-else');
  db.replace(activityPath, activity());
  db.replace(enrollmentPath(), { ...audit, ...request, studentId: 'student', status: 'ACTIVE' });
  await rejects(db.cancel('student', db.cancelData()), 'failed-precondition', 'INVALID_ENROLLMENT');
  assert.equal(db.seats(), 0);
});

test('trusted reads scope both lookup and list to the caller, preserve timestamps and reject alternate IDs', async () => {
  const db = setup();
  db.replace(activityPath, activity({ capacity: 2 }));
  await db.enroll('student', request);
  assert.deepEqual(await db.readOwn('highschool', request), { enrollment: null });
  await db.enroll('highschool', request);
  const result = (await db.readOwn('student', request)).enrollment;
  assert.equal(result.studentId, 'student');
  assert.equal(result.status, 'ACTIVE');
  assert.deepEqual(result.updatedAt, revision(db.enrollment().updatedAt));
  const list = (await db.listOwn('student', {})).enrollments;
  assert.deepEqual(list, [result]);
  await rejects(db.readOwn('highschool', { ...request, studentId: 'student' }), 'invalid-argument');
  await rejects(db.listOwn('highschool', { uid: 'student' }), 'invalid-argument');
  db.replace('users/student', profile('STUDENT', { status: 'BANNED' }));
  await rejects(db.readOwn('student', request), 'permission-denied');
  await rejects(db.listOwn('student', {}), 'permission-denied');
  await rejects(db.readOwn(null, request), 'unauthenticated');
  db.replace('enrollments/non-canonical', db.enrollment('highschool'));
  await rejects(db.listOwn('highschool', {}), 'failed-precondition', 'INVALID_ENROLLMENT');
});

test('pagination uses the exact timestamp and canonical ID tie breaker without showing other students', async () => {
  const db = setup();
  const ids = new Set();
  for (let i = 0; i < 30; i++) {
    const activityId = `item-${i}`;
    const id = pairId(activityId, 'student');
    ids.add(id);
    db.replace(`enrollments/${id}`, { ...audit, activityId, studentId: 'student', status: 'CANCELLED' });
  }
  await db.enroll('highschool', request);
  const first = await db.listOwn('student', {});
  assert.equal(first.enrollments.length, 25);
  assert.equal(first.hasMore, true);
  const { id, updatedAt } = first.enrollments.at(-1);
  const page = await db.listOwn('student', { after: { id, updatedAt } });
  assert.equal(page.hasMore, false);
  assert.equal(page.enrollments.length, 5);
  assert.deepEqual(new Set([...first.enrollments, ...page.enrollments].map((entry) => entry.id)), ids);
  await rejects(db.listOwn('student', { after: {
    id: pairId('example', 'highschool'), updatedAt,
  } }), 'invalid-argument');
});

test('Firestore retry exhaustion reports an actionable conflict', async () => {
  const db = {
    collection: () => ({ doc: () => ({}) }),
    async runTransaction() { throw Object.assign(new Error('Contention'), { code: 10 }); },
  };
  await rejects(enrollmentOperations(db).enroll('student', request), 'aborted', 'TRANSACTION_CONFLICT');
});

test('FB-05 seed uses the same UTF-8 IDs, counters and active/cancelled/completed records', async () => {
  const seed = fixtures();
  const enrollments = seed.content.filter(({ path }) => path.startsWith('enrollments/'));
  assert.equal(enrollments.length, 45);
  assert.equal(pairId('š•kola', 'U.☀️'), 'v1.xaHigKJrb2xh.VS7imIDvuI8');
  assert.throws(() => pairId('a'.repeat(1200), 'b'), { code: 'invalid-argument' });
  assert.throws(() => pairId('\ud800', 'b'), { code: 'invalid-argument' });
  const docs = new Map([...seed.catalog, ...seed.content].map(({ path, fields }) => [path, fields]));
  for (const { uid, ...user } of seed.users) docs.set(`users/${uid}`, { ...user, ...audit, status: 'ACTIVE' });
  for (const { path, fields } of enrollments) {
    assert.equal(path, `enrollments/${pairId(fields.activityId, fields.studentId)}`);
    assert.ok(docs.has(`users/${fields.studentId}`));
  }
  for (const [path, fields] of docs) {
    if (!path.startsWith('activities/')) continue;
    const id = path.split('/')[1];
    assert.equal(fields.reservedSeatCount, enrollments.filter(
      ({ fields }) => fields.activityId === id && fields.status !== 'CANCELLED'
    ).length);
  }
  const db = setup(docs);
  const row = enrollments.find(({ fields }) => fields.status === 'CANCELLED' &&
    fields.activityId === 'fb05-activity-04');
  const { studentId, activityId, createdAt } = row.fields;
  db.time(Timestamp.fromDate(new Date('2026-12-08T00:00:00Z')));
  await db.enroll(studentId, { activityId });
  assert.ok(docs.get(row.path).createdAt.isEqual(createdAt));
  assert.equal(docs.get(row.path).status, 'ACTIVE');
  assert.equal(docs.get(`activities/${activityId}`).reservedSeatCount, 6);
});

function managerSetup() {
  const db = setup();
  db.replace('schools/school-one', { name: 'School one' });
  db.replace('schools/school-two', { name: 'School two' });
  db.replace('users/professor', profile('PROFESSOR', { schoolId: 'school-one', email: 'professor@example.invalid' }));
  db.replace('users/other-professor', profile('PROFESSOR', { schoolId: 'school-two', email: 'other-professor@example.invalid' }));
  db.replace('users/admin', profile('ADMIN', { email: 'admin@example.invalid' }));
  db.replace('users/banned', profile('ADMIN', { status: 'BANNED', email: 'banned@example.invalid' }));
  return db;
}

test('roster authorization is activity scoped and lookup only returns the minimum eligible identity', async () => {
  const db = managerSetup();
  const lookup = { ...request, email: ' STUDENT@EXAMPLE.INVALID ' };
  assert.deepEqual(await db.lookupParticipant('professor', lookup), {
    participant: { studentId: 'student', displayName: 'Fictional participant' },
  });
  assert.deepEqual(await db.lookupParticipant('admin', { ...request, email: 'admin@example.invalid' }),
    { participant: null });
  assert.deepEqual(await db.lookupParticipant('professor', { ...request, email: 'missing@example.invalid' }),
    { participant: null });
  for (const uid of ['student', 'highschool', 'banned', 'missing', 'other-professor']) {
    await rejects(db.lookupParticipant(uid, lookup), 'permission-denied');
    await rejects(db.listParticipants(uid, request), 'permission-denied');
    await rejects(db.addParticipant(uid, { ...request, studentId: 'student' }), 'permission-denied');
  }
  await rejects(db.lookupParticipant(null, lookup), 'unauthenticated');
  await rejects(db.lookupParticipant('professor', { ...request, email: 'student' }), 'invalid-argument');
  db.replace(activityPath, activity({ schoolId: 'school-two' }));
  assert.equal((await db.addParticipant('admin', { ...request, studentId: 'highschool' })).status, 'ACTIVE');
  await rejects(db.getParticipant('professor', { ...request, studentId: 'highschool' }), 'permission-denied');
  const roster = (await db.listParticipants('admin', request)).participants;
  assert.equal(roster.length, 1);
  assert.deepEqual(Object.keys(roster[0]).sort(), ['displayName', 'enrollment']);
  assert.equal(roster[0].enrollment.studentId, 'highschool');
  assert.equal(roster[0].displayName, 'Fictional participant');
  assert.deepEqual(await db.getParticipant('admin', { ...request, studentId: 'student' }), { participant: null });
});

test('manager enrollment reuses the same canonical document, eligibility, status and capacity guards', async () => {
  const db = managerSetup();
  const target = { ...request, studentId: 'student' };
  for (const studentId of ['banned', 'admin', 'missing', 'professor']) {
    await rejects(db.addParticipant('professor', { ...target, studentId }), 'permission-denied', 'INELIGIBLE_PARTICIPANT');
  }
  for (const status of ['CANCELLED', 'REMOVED']) {
    db.replace(activityPath, activity({ status }));
    await rejects(db.addParticipant('professor', target), 'failed-precondition', 'ACTIVITY_UNPUBLISHED');
  }
  db.replace(activityPath, activity());
  await db.addParticipant('professor', target);
  await rejects(db.enroll('student', request), 'already-exists', 'ALREADY_ENROLLED');
  await rejects(db.addParticipant('admin', target), 'already-exists', 'ALREADY_ENROLLED');
  await rejects(db.addParticipant('professor', { ...target, studentId: 'highschool' }), 'resource-exhausted', 'ACTIVITY_FULL');
  assert.equal(db.seats(), 1);
});

test('manager removal and student cancellation serialize and preserve the original enrollment', async () => {
  const db = managerSetup();
  const target = { ...request, studentId: 'student' };
  await db.addParticipant('professor', target);
  const original = db.enrollment();
  const removal = { ...target, revision: revision(original.updatedAt) };
  for (const uid of ['other-professor', 'student', 'highschool', 'banned', 'missing']) {
    await rejects(db.removeParticipant(uid, removal), 'permission-denied');
  }
  const concurrent = await Promise.all([
    db.removeParticipant('professor', removal), db.cancel('student', db.cancelData()),
  ]);
  assert.deepEqual(concurrent.map((result) => result.changed).sort(), [false, true]);
  assert.equal(db.seats(), 0);
  const cancelled = db.enrollment();
  assert.equal(cancelled.createdAt, original.createdAt);
  assert.equal(cancelled.studentId, original.studentId);
  assert.ok(cancelled.cancellationReason);
  assert.equal((await db.removeParticipant('admin', removal)).changed, false);
  assert.equal(db.enrollment(), cancelled);

  await db.enroll('student', request);
  await rejects(db.removeParticipant('admin', removal), 'failed-precondition', 'STALE_ENROLLMENT');
  db.time(stamp(20));
  await db.complete('student', db.completeData());
  await rejects(db.removeParticipant('admin', { ...target, revision: revision(db.enrollment().updatedAt) }),
    'failed-precondition', 'ENROLLMENT_CLOSED');
  assert.equal(db.seats(), 1);
});

test('a retried roster transaction sees concurrent capacity and professor assignment changes', async () => {
  for (const [beforeCommit, code] of [
    [(db) => db.replace(activityPath, activity({ reservedSeatCount: 1 })), 'resource-exhausted'],
    [(db) => db.replace('users/professor', profile('PROFESSOR', { schoolId: 'school-two' })), 'permission-denied'],
  ]) {
    const db = managerSetup();
    db.replace(activityPath, activity({ capacity: 2, reservedSeatCount: 1 }));
    db.beforeCommit(() => beforeCommit(db));
    await rejects(db.addParticipant('professor', { ...request, studentId: 'student' }), code);
    assert.equal(db.seats(), 1);
    assert.equal(db.enrollment(), undefined);
  }
});

test('roster pagination uses the activity scope and retains historical rows at tied timestamps', async () => {
  const db = managerSetup();
  for (let index = 0; index < 27; index++) {
    const studentId = `fixture-${index}`;
    const id = pairId(request.activityId, studentId);
    db.replace(`enrollments/${id}`, { ...audit, ...request, studentId, status: 'CANCELLED' });
  }
  const first = await db.listParticipants('professor', request);
  assert.equal(first.hasMore, true);
  assert.equal(first.participants.length, 25);
  const { id, updatedAt } = first.participants.at(-1).enrollment;
  const next = await db.listParticipants('professor', { ...request, after: { id, updatedAt } });
  assert.equal(next.hasMore, false);
  assert.equal(next.participants.length, 2);
  const all = [...first.participants, ...next.participants];
  assert.equal(new Set(all.map((row) => row.enrollment.id)).size, 27);
  assert.ok(all.every((row) => row.displayName === null));
  await rejects(db.listParticipants('professor', { ...request, after: {
    id: pairId('other-activity', 'student'), updatedAt,
  } }), 'invalid-argument');
});

const term = (id, start, end) => ({ id, startsAt: revision(stamp(start)), endsAt: revision(stamp(end)) });
const scheduleInput = (db, slots) => ({
  ...request, revision: revision(db.documents.get(activityPath).updatedAt), slots,
});

function scheduleFixture() {
  const db = setup();
  db.replace('schools/school-one', {});
  db.replace('schools/school-two', {});
  db.replace('users/admin', profile('ADMIN'));
  db.replace('users/professor', profile('PROFESSOR', { schoolId: 'school-one' }));
  db.replace('users/elsewhere', profile('PROFESSOR', { schoolId: 'school-two' }));
  db.replace('users/banned', profile('ADMIN', { status: 'BANNED' }));
  return db;
}

test('a legacy activity gains stable terms and keeps existing attendance and activity-level capacity', async () => {
  const db = scheduleFixture();
  await db.enroll('student', request);
  const current = db.enrollment('student');
  const createdAt = db.documents.get(activityPath).createdAt;
  assert.equal(db.documents.get(activityPath).timeSlots, undefined);
  const first = term('legacy', 10, 20);
  const second = term('second', 50, 60);
  await db.schedule('admin', scheduleInput(db, [second, first]));
  const saved = db.documents.get(activityPath);
  assert.deepEqual(saved.timeSlots.map(({ id }) => id), ['legacy', 'second']);
  assert.ok(saved.startsAt.isEqual(stamp(10)) && saved.endsAt.isEqual(stamp(60)));
  await rejects(db.enroll('highschool', request), 'resource-exhausted', 'ACTIVITY_FULL');
  db.time(stamp(25));
  await rejects(db.enroll('highschool', request), 'failed-precondition', 'ACTIVITY_STARTED');
  await rejects(db.complete('student', db.completeData()), 'failed-precondition', 'ACTIVITY_ONGOING');
  await db.schedule('admin', scheduleInput(db, [term('second', 55, 65), first]));
  assert.equal(db.documents.get(activityPath).timeSlots[1].id, 'second');
  await db.schedule('professor', scheduleInput(db, [first]));
  db.time(stamp(65));
  await db.complete('student', db.completeData());
  assert.equal(db.enrollment('student').status, 'COMPLETED');
  assert.ok(db.enrollment('student').createdAt.isEqual(current.createdAt));
  assert.ok(db.documents.get(activityPath).createdAt.isEqual(createdAt));
  assert.equal(db.seats(), 1);
});

test('slot writes reject ordinary users, a cross-school professor, and invalid or overlapping schedules', async () => {
  const db = scheduleFixture();
  const valid = scheduleInput(db, [term('a', 10, 20), term('b', 20, 25)]);
  for (const uid of ['student', 'highschool', 'elsewhere', 'banned', 'missing']) {
    await rejects(db.schedule(uid, valid), 'permission-denied');
  }
  await rejects(db.schedule(undefined, valid), 'unauthenticated');
  await rejects(db.schedule('admin', scheduleInput(db, [])), 'invalid-argument', 'SLOT_COUNT');
  await rejects(db.schedule('admin', scheduleInput(db, [term('a', 20, 20)])), 'invalid-argument', 'SLOT_INTERVAL');
  await rejects(db.schedule('admin', scheduleInput(db, [term('a', 10, 21), term('b', 20, 25)])), 'invalid-argument', 'SLOT_OVERLAP');
  await rejects(db.schedule('admin', scheduleInput(db, [term('a', 10, 20), term('a', 20, 25)])), 'invalid-argument');
  assert.equal(db.documents.get(activityPath).timeSlots, undefined);
  await db.schedule('professor', valid);
  await rejects(db.schedule('admin', valid), 'failed-precondition', 'STALE_ACTIVITY');
  db.replace(activityPath, { ...db.documents.get(activityPath), status: 'REMOVED' });
  await rejects(db.schedule('admin', scheduleInput(db, valid.slots)), 'failed-precondition', 'ACTIVITY_REMOVED');
});

test('a retried schedule write does not overwrite a concurrent enrollment or role change', async () => {
  const db = scheduleFixture();
  const input = scheduleInput(db, [term('legacy', 10, 20), term('later', 30, 40)]);
  db.beforeCommit(() => db.replace(activityPath, activity({ reservedSeatCount: 1, updatedAt: stamp(2) })));
  await rejects(db.schedule('admin', input), 'failed-precondition', 'STALE_ACTIVITY');
  assert.equal(db.seats(), 1);
  assert.equal(db.documents.get(activityPath).timeSlots, undefined);
  db.beforeCommit(() => db.replace('users/professor', profile('PROFESSOR', { schoolId: 'school-two' })));
  await rejects(db.schedule('professor', scheduleInput(db, input.slots)), 'permission-denied');
  assert.equal(db.retries(), 2);
});
