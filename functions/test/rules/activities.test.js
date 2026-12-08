import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import {
  collection, deleteDoc, deleteField, doc, documentId, getDocFromServer, getDocsFromServer,
  limit, orderBy, query, serverTimestamp, setDoc, Timestamp, updateDoc, where, writeBatch,
} from 'firebase/firestore';

const scoped = process.env.SPARK_CLOUD_ENROLLMENT_RULES === '1';
const projectId = 'demo-asta-sad-fb12';
const at = (date) => Timestamp.fromDate(new Date(date));
const beforeDeadline = at('2026-11-20T09:00:00Z');
const afterDeadline = at('2026-12-18T09:00:00Z');
const deadline = at('2026-12-08T00:00:00Z');
const audit = { createdAt: at('2026-10-01T00:00:00Z'), updatedAt: at('2026-10-01T00:00:00Z') };
const school = { name: 'Local school', city: 'Local city', description: 'Rules test fixture', ...audit };
const fixtures = [
  ['own-published', { startsAt: beforeDeadline }],
  ['other-published', { schoolId: 'school-b', startsAt: afterDeadline, type: 'FAIR' }],
  ['own-cancelled', { status: 'CANCELLED', reservedSeatCount: 2, visitCount: 6 }],
  ['other-cancelled', { schoolId: 'school-b', status: 'CANCELLED' }],
  ['own-removed', { status: 'REMOVED' }],
];

function activity(overrides = {}) {
  return {
    schoolId: 'school-a', authorId: 'professor', title: 'Radionica', description: 'Prva linija\nDruga linija',
    type: 'WORKSHOP', startsAt: afterDeadline, endsAt: at('2026-12-18T11:00:00Z'), location: 'Sala',
    capacity: 12, cost: 500, reservedSeatCount: 0, status: 'PUBLISHED', ...audit, ...overrides,
  };
}

function profile(uid, role, extra = {}) {
  return { displayName: uid, email: `${uid}@example.invalid`, role, status: 'ACTIVE', ...audit, ...extra };
}

test('FB-12 activity permissions in an isolated project', async (suite) => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId, 'Use the dedicated demo emulator project.');
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
  const path = scoped ? '../../../firebase/spark-enrollment/firestore.rules' : '../../../firestore.rules';
  const rules = await readFile(new URL(path, import.meta.url), 'utf8');
  const env = await initializeTestEnvironment({ projectId, firestore: { host: '127.0.0.1', port: 8080, rules } });
  suite.after(() => env.cleanup());
  const client = (uid, claims) => env.authenticatedContext(uid, claims).firestore();
  const admin = client('admin');
  const professor = client('professor');
  const student = client('student');
  const highschool = client('highschool');
  const ref = (db, id) => doc(db, 'activities', id);
  const read = (db, id) => getDocFromServer(ref(db, id));
  const list = (db, ...filters) => getDocsFromServer(query(
    collection(db, 'activities'), ...filters, orderBy('startsAt'), orderBy(documentId()), limit(25),
  ));
  const managementList = (db, ...filters) => getDocsFromServer(query(
    collection(db, 'activities'), ...filters, orderBy('startsAt', 'desc'), orderBy(documentId(), 'desc'), limit(26),
  ));
  const publish = where('status', '==', 'PUBLISHED');
  const own = where('schoolId', '==', 'school-a');
  const other = where('schoolId', '==', 'school-b');
  const cancelled = where('status', '==', 'CANCELLED');
  const ids = (result) => result.docs.map((row) => row.id);
  const create = (db, id, who, extra = {}) => setDoc(ref(db, id), activity({
    authorId: who, createdAt: serverTimestamp(), updatedAt: serverTimestamp(), ...extra,
  }));
  const change = (db, id, extra) => updateDoc(ref(db, id), { updatedAt: serverTimestamp(), ...extra });

  await env.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    assert.ok((await getDocsFromServer(collection(db, 'activities'))).empty, 'Expected fresh emulator data.');
    const batch = writeBatch(db);
    for (const id of ['school-a', 'school-b']) batch.set(doc(db, 'schools', id), school);
    for (const [uid, data] of [
      ['admin', profile('admin', 'ADMIN')],
      ['professor', profile('professor', 'PROFESSOR', { schoolId: 'school-a' })],
      ['student', profile('student', 'STUDENT')],
      ['highschool', profile('highschool', 'HIGHSCHOOL_STUDENT')],
      ['banned', profile('banned', 'ADMIN', { status: 'BANNED' })],
      ['invalid', profile('invalid', 'PROFESSOR', { schoolId: 'missing-school' })],
    ]) batch.set(doc(db, 'users', uid), data);
    for (const [id, fields] of fixtures) batch.set(ref(db, id), activity(fields));
    batch.set(doc(db, 'enrollments/retained'), { activityId: 'own-cancelled' });
    batch.set(doc(db, 'questions/private'), { authorId: 'highschool' });
    await batch.commit();
  });

  await suite.test('published list and detail match the same role policy across schools', async () => {
    for (const db of [student, highschool, professor, admin]) {
      assert.deepEqual(ids(await assertSucceeds(list(db, publish))), ['own-published', 'other-published']);
      assert.ok((await assertSucceeds(read(db, 'other-published'))).exists());
      assert.deepEqual(ids(await assertSucceeds(list(db, publish, own,
        where('type', '==', 'WORKSHOP'), where('startsAt', '>=', beforeDeadline), where('startsAt', '<', deadline)))),
      ['own-published']);
    }
    for (const db of [student, highschool, client('student', { role: 'ADMIN', schoolId: 'school-a' })]) {
      await assertFails(read(db, 'own-cancelled'));
      await assertFails(read(db, 'own-removed'));
      await assertFails(read(db, 'missing'));
      await assertFails(list(db));
      await assertFails(list(db, own));
      await assertFails(list(db, where('status', 'in', ['PUBLISHED', 'CANCELLED'])));
    }
  });

  await suite.test('professors can list unpublished rows only within their trusted school', async () => {
    assert.ok((await assertSucceeds(read(professor, 'own-removed'))).exists());
    assert.ok((await assertSucceeds(read(professor, 'own-cancelled'))).exists());
    assert.deepEqual(ids(await assertSucceeds(list(professor, own, cancelled))), ['own-cancelled']);
    assert.deepEqual(ids(await assertSucceeds(list(professor, own))), ['own-published', 'own-cancelled', 'own-removed']);
    await assertSucceeds(list(professor, other, publish));
    await assertFails(read(professor, 'other-cancelled'));
    await assertFails(list(professor, cancelled));
    await assertFails(list(professor, other, cancelled));
    await assertFails(list(professor, where('schoolId', 'in', ['school-a', 'school-b']), cancelled));
  });

  await suite.test('admins can query both date ranges and read all statuses or an absent document', async () => {
    assert.equal((await assertSucceeds(list(admin))).size, fixtures.length);
    assert.deepEqual(ids(await assertSucceeds(list(admin, publish, where('startsAt', '<', deadline)))), ['own-published']);
    assert.deepEqual(ids(await assertSucceeds(list(admin, publish, where('startsAt', '>=', deadline)))), ['other-published']);
    assert.deepEqual(ids(await assertSucceeds(list(admin, cancelled))), ['other-cancelled', 'own-cancelled']);
    assert.ok((await assertSucceeds(read(admin, 'own-removed'))).exists());
    assert.equal((await assertSucceeds(read(admin, 'missing'))).exists(), false);
  });

  await suite.test('ACT-05 management list uses descending status and school-scoped queries', async () => {
    const removed = where('status', '==', 'REMOVED');
    assert.deepEqual(ids(await assertSucceeds(managementList(admin, cancelled))), ['own-cancelled', 'other-cancelled']);
    assert.deepEqual(ids(await assertSucceeds(managementList(professor, cancelled, own))), ['own-cancelled']);
    assert.deepEqual(ids(await assertSucceeds(managementList(professor, removed, own))), ['own-removed']);
    await assertFails(managementList(professor, removed));
    await assertFails(managementList(professor, cancelled, other));
    await assertFails(managementList(student, cancelled, own));
    await assertFails(managementList(highschool, removed, own));
  });

  await suite.test('inactive and unauthorized callers cannot read or write', async () => {
    for (const [uid, db] of [
      ['anonymous', env.unauthenticatedContext().firestore()],
      ['missing', client('missing', { role: 'ADMIN' })],
      ['banned', client('banned', { status: 'ACTIVE' })],
      ['invalid', client('invalid')],
    ]) {
      await assertFails(list(db, publish));
      await assertFails(read(db, 'own-published'));
      await assertFails(create(db, 'denied', uid));
      await assertFails(change(db, 'own-published', { title: 'Denied edit' }));
    }
    for (const [uid, db] of [['student', student], ['highschool', highschool]]) {
      await assertFails(create(db, 'denied', uid));
      await assertFails(change(db, 'own-published', { status: 'CANCELLED' }));
      await assertFails(change(db, 'own-published', { title: 'Denied edit' }));
      await assertFails(deleteDoc(ref(db, 'own-published')));
    }
  });

  await suite.test('admin creates, edits, cancels, and soft-removes while retaining history', async () => {
    await assertSucceeds(create(admin, 'admin-created', 'admin', { schoolId: 'school-b' }));
    const created = (await read(admin, 'admin-created')).data();
    assert.equal(created.createdAt.isEqual(created.updatedAt), true);
    await assertSucceeds(change(admin, 'admin-created', { capacity: 16, cost: 0, title: 'New title' }));
    await assertSucceeds(change(admin, 'admin-created', { status: 'CANCELLED' }));
    await assertSucceeds(change(admin, 'admin-created', { status: 'REMOVED' }));
    const removed = (await read(admin, 'admin-created')).data();
    assert.equal(removed.status, 'REMOVED');
    assert.equal(removed.createdAt.isEqual(created.createdAt), true);
    assert.equal(removed.authorId, 'admin');
    assert.equal(removed.schoolId, 'school-b');
    assert.equal(removed.capacity, 16);
    assert.equal(removed.reservedSeatCount, 0);
    await assertSucceeds(change(admin, 'own-cancelled', { status: 'REMOVED' }));
    const retained = (await read(admin, 'own-cancelled')).data();
    assert.equal(retained.reservedSeatCount, 2);
    assert.equal(retained.visitCount, 6);
    await env.withSecurityRulesDisabled(async (context) =>
      assert.equal((await getDocFromServer(doc(context.firestore(), 'enrollments/retained'))).get('activityId'), 'own-cancelled'));
    await assertFails(deleteDoc(ref(admin, 'admin-created')));
  });

  await suite.test('professor writes are school-scoped and can edit another author in the same school', async () => {
    await assertSucceeds(create(professor, 'prof-created', 'professor'));
    await assertSucceeds(change(professor, 'prof-created', { description: 'Izmena\nDruga linija' }));
    await assertSucceeds(create(admin, 'admin-own', 'admin'));
    await assertSucceeds(change(professor, 'admin-own', { location: 'Nova sala' }));
    await assertSucceeds(change(professor, 'prof-created', { status: 'CANCELLED' }));
    await assertSucceeds(change(professor, 'prof-created', { status: 'REMOVED' }));
    await assertFails(create(professor, 'forged-school', 'professor', { schoolId: 'school-b' }));
    await assertFails(change(professor, 'other-published', { title: 'Wrong school' }));
    await assertFails(change(professor, 'other-published', { status: 'REMOVED' }));
    await assertFails(change(professor, 'admin-own', { schoolId: 'school-b' }));
    await assertFails(deleteDoc(ref(professor, 'prof-created')));
  });

  await suite.test('create rejects forged ownership, audit, backend-managed fields, and invalid data', async () => {
    for (const extra of [
      { authorId: 'professor' }, { schoolId: 'missing-school' }, { schoolId: 'schools/school-a' },
      { title: '' }, { description: '\n\t' }, { location: 5 }, { title: '\u00a0' },
      { endsAt: afterDeadline }, { startsAt: 'wrong type' }, { capacity: 0 }, { capacity: 1.5 },
      { capacity: 2147483648 }, { cost: -1 }, { cost: 0.5 }, { cost: '5' },
      { status: 'CANCELLED' }, { status: 'REMOVED' }, { type: 'INVALID' },
      { reservedSeatCount: 1 }, { visitCount: 0 }, { createdAt: audit.createdAt }, { arbitrary: true },
    ]) await assertFails(create(admin, 'bad-create', 'admin', extra));
    const { description, ...incomplete } = activity({ authorId: 'admin', createdAt: serverTimestamp(), updatedAt: serverTimestamp() });
    await assertFails(setDoc(ref(admin, 'bad-create'), incomplete));
  });

  await suite.test('FB-13 enrollment and activity-counter writes are blocked for client SDKs', async () => {
    const enrollmentId = `v1.${Buffer.from('own-published').toString('base64url')}.${Buffer.from('student').toString('base64url')}`;
    const enrollmentRef = (db) => doc(db, 'enrollments', enrollmentId);
    await assertFails(setDoc(enrollmentRef(student), {
      activityId: 'own-published', studentId: 'student', status: 'ACTIVE',
      createdAt: serverTimestamp(), updatedAt: serverTimestamp(),
    }));
    await env.withSecurityRulesDisabled((context) => setDoc(enrollmentRef(context.firestore()), {
      activityId: 'own-published', studentId: 'student', status: 'ACTIVE', ...audit,
    }));
    for (const db of [student, highschool, professor, admin]) {
      await assertFails(updateDoc(enrollmentRef(db), { status: 'CANCELLED', updatedAt: serverTimestamp() }));
      await assertFails(deleteDoc(enrollmentRef(db)));
      await assertFails(change(db, 'own-published', { reservedSeatCount: 1 }));
    }
  });

  await suite.test('edits protect ownership, counters, timestamps, and terminal states', async () => {
    const target = 'other-cancelled';
    await env.withSecurityRulesDisabled((context) => updateDoc(ref(context.firestore(), target), {
      reservedSeatCount: 4, visitCount: 7,
    }));
    await assertSucceeds(change(admin, target, { capacity: 4 }));
    for (const extra of [
      { authorId: 'admin' }, { schoolId: 'school-a' }, { createdAt: serverTimestamp() }, { updatedAt: audit.updatedAt },
      { reservedSeatCount: 0 }, { reservedSeatCount: deleteField() }, { visitCount: 0 }, { visitCount: deleteField() },
      { capacity: 3 }, { capacity: 0 }, { endsAt: afterDeadline }, { cost: -1 }, { status: 'PUBLISHED' },
      { status: 'INVALID' }, { status: 'REMOVED', title: 'Combined mutation' }, { private: true },
    ]) await assertFails(change(admin, target, extra));
    await assertFails(change(admin, 'own-removed', { status: 'CANCELLED' }));
    await assertFails(change(admin, 'own-removed', { title: 'Terminal edit' }));
    await assertFails(change(admin, target, {}));
    await assertFails(updateDoc(ref(admin, target), { title: 'Missing server timestamp' }));
    await assertSucceeds(change(admin, 'admin-own', { status: 'REMOVED' }));
    for (const path of ['enrollments/retained', 'questions/private', 'activities/own-published/private/item']) {
      await assertFails(getDocFromServer(doc(admin, path)));
      await assertFails(setDoc(doc(admin, path), { forbidden: true }));
    }
  });

  await suite.test('explicit schedules and their bounds cannot be forged through client writes', async () => {
    const id = 'protected-schedule';
    const schedule = [{ id: 'legacy', startsAt: afterDeadline, endsAt: at('2026-12-18T11:00:00Z') }];
    await assertFails(create(admin, id, 'admin', { timeSlots: schedule }));
    await assertSucceeds(create(professor, id, 'professor'));
    await assertFails(change(admin, id, { timeSlots: schedule }));
    await env.withSecurityRulesDisabled((context) => updateDoc(ref(context.firestore(), id), { timeSlots: schedule }));
    assert.equal((await assertSucceeds(read(student, id))).get('timeSlots').length, 1);
    await assertSucceeds(change(professor, id, { capacity: 13, title: 'Novi naslov' }));
    for (const db of [admin, professor, student, highschool]) {
      await assertFails(change(db, id, { endsAt: at('2026-12-18T13:00:00Z') }));
      await assertFails(change(db, id, { timeSlots: deleteField() }));
    }
    await assertSucceeds(change(admin, id, { status: 'CANCELLED' }));
  });
});
