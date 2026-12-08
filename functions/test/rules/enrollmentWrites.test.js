import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import { doc, getDocFromServer, runTransaction, serverTimestamp, Timestamp, writeBatch } from 'firebase/firestore';
import { pairId } from '../../src/pairId.js';

const projectId = 'demo-asta-sad-spark02';
const cloudStage = process.env.SPARK_CLOUD_ENROLLMENT_RULES === '1';
const student = 'student-one';
const highschool = 'highschool-one';
const activityDoc = (db, id) => doc(db, 'activities', id);
const signup = (db, id, uid) => doc(db, 'enrollments', pairId(id, uid));
const now = Date.now();
const old = new Timestamp(Math.floor(now / 1000) - 3600, 123456000);
const future = Timestamp.fromMillis(now + 3_600_000);
const later = Timestamp.fromMillis(now + 7_200_000);
const audit = { createdAt: old, updatedAt: old };
const activity = {
  schoolId: 'school-a', authorId: 'admin', title: 'Radionica', description: 'Opis',
  type: 'WORKSHOP', location: 'Učionica', capacity: 2, reservedSeatCount: 0,
  cost: 0, status: 'PUBLISHED', startsAt: future, endsAt: later, ...audit,
};
const active = (id, uid) => ({
  activityId: id, studentId: uid, status: 'ACTIVE',
  createdAt: serverTimestamp(), updatedAt: serverTimestamp(),
});
const seats = (reservedSeatCount) => ({ reservedSeatCount, updatedAt: serverTimestamp() });

function enroll(db, id, uid, beforeFirstWrite) {
  let initialAttempt = true;
  return runTransaction(db, async (tx) => {
    const profile = await tx.get(doc(db, 'users', uid));
    const event = await tx.get(activityDoc(db, id));
    const row = await tx.get(signup(db, id, uid));
    if (row.exists() && row.get('status') !== 'CANCELLED') throw new Error('ALREADY_ENROLLED');
    if (event.get('reservedSeatCount') >= event.get('capacity')) throw new Error('FULL');
    if (initialAttempt && beforeFirstWrite) {
      initialAttempt = false;
      await beforeFirstWrite();
    }
    const fields = { ...active(id, uid), participantDisplayName: profile.get('displayName') };
    tx.set(row.ref, row.exists() ? { ...fields, createdAt: row.get('createdAt') } : fields);
    tx.update(event.ref, seats(event.get('reservedSeatCount') + 1));
  });
}

function pair(db, id, uid, row = active(id, uid), patch = seats(1), enrollmentRef = signup(db, id, uid)) {
  const batch = writeBatch(db);
  batch.set(enrollmentRef, row);
  batch.update(activityDoc(db, id), patch);
  return batch.commit();
}

test('SPARK-02 atomic enrollment rules', { timeout: 120_000 }, async (suite) => {
  const rulesFile = cloudStage ? '../../../firebase/spark-enrollment/firestore.rules' : '../../../firestore.rules';
  const rules = await readFile(new URL(rulesFile, import.meta.url), 'utf8');
  const env = await initializeTestEnvironment({ projectId, firestore: { host: '127.0.0.1', port: 8080, rules } });
  suite.after(() => env.cleanup());
  await env.clearFirestore();
  const client = (uid) => env.authenticatedContext(uid, { role: 'ADMIN' }).firestore();
  const inspect = (check) => env.withSecurityRulesDisabled((context) => check(context.firestore()));
  const unicode = 'termin-ž';
  const started = Timestamp.fromMillis(now - 600_000);
  const futureEnd = Timestamp.fromMillis(now + 10_800_000);

  await inspect(async (db) => {
    const batch = writeBatch(db);
    for (const id of ['school-a', 'school-b']) batch.set(doc(db, 'schools', id), { name: id });
    batch.set(doc(db, 'programs', 'program-a'), { schoolId: 'school-a' });
    for (const [uid, role, status, assignment] of [
      [student, 'STUDENT', 'ACTIVE', { programId: 'program-a' }],
      [highschool, 'HIGHSCHOOL_STUDENT', 'ACTIVE', { schoolId: 'school-a' }],
      ['banned', 'STUDENT', 'BANNED', {}], ['inactive', 'STUDENT', 'INACTIVE', {}],
      ['admin', 'ADMIN', 'ACTIVE', {}], ['professor', 'PROFESSOR', 'ACTIVE', { schoolId: 'school-a' }],
      ['other-professor', 'PROFESSOR', 'ACTIVE', { schoolId: 'school-b' }],
      ['bad-assignment', 'STUDENT', 'ACTIVE', { schoolId: 'missing-school' }],
    ]) {
      batch.set(doc(db, 'users', uid), { displayName: uid, email: uid + '@example.invalid', role, status, ...assignment, ...audit });
    }
    for (const id of [unicode, 'denied', 'rejoin', 'completed', 'tamper']) {
      batch.set(activityDoc(db, id), activity);
    }
    batch.set(activityDoc(db, 'highschool'), {
      ...activity, endsAt: futureEnd,
      timeSlots: [
        { id: 'first', startsAt: future, endsAt: later },
        { id: 'second', startsAt: later, endsAt: futureEnd },
      ],
    });
    batch.set(activityDoc(db, 'manager'), { ...activity, reservedSeatCount: 2 });
    batch.set(activityDoc(db, 'last-seat'), { ...activity, capacity: 1 });
    batch.set(activityDoc(db, 'full'), { ...activity, reservedSeatCount: 2 });
    batch.set(activityDoc(db, 'cancelled'), { ...activity, status: 'CANCELLED' });
    batch.set(activityDoc(db, 'removed'), { ...activity, status: 'REMOVED' });
    batch.set(activityDoc(db, 'first-term-started'), {
      ...activity, startsAt: started, endsAt: futureEnd,
      timeSlots: [
        { id: 'first', startsAt: started, endsAt: future },
        { id: 'second', startsAt: later, endsAt: futureEnd },
      ],
    });
    batch.set(signup(db, 'rejoin', student), {
      activityId: 'rejoin', studentId: student, status: 'CANCELLED', cancellationReason: 'Prethodno otkazano', ...audit,
    });
    batch.set(signup(db, 'completed', student), { activityId: 'completed', studentId: student, status: 'COMPLETED', ...audit });
    await batch.commit();
  });

  await suite.test('student and high-school signup use the canonical documents and matching audit time', async () => {
    for (const [id, uid] of [[unicode, student], ['highschool', highschool]]) {
      const db = client(uid);
      assert.equal((await assertSucceeds(getDocFromServer(signup(db, id, uid)))).exists(), false);
      const other = uid === student ? highschool : student;
      await assertFails(getDocFromServer(signup(db, id, other)));
      await assertSucceeds(enroll(db, id, uid));
      const row = await getDocFromServer(signup(db, id, uid));
      const event = await getDocFromServer(activityDoc(db, id));
      assert.equal(row.get('status'), 'ACTIVE');
      assert.equal(row.get('studentId'), uid);
      assert.equal(row.get('participantDisplayName'), uid);
      assert.equal(row.get('email'), undefined);
      assert.ok(row.get('createdAt').isEqual(row.get('updatedAt')));
      assert.ok(row.get('updatedAt').isEqual(event.get('updatedAt')));
      assert.equal(event.get('reservedSeatCount'), 1);
      await assertFails(getDocFromServer(signup(client(other), id, uid)));
      await assert.rejects(enroll(db, id, uid), /ALREADY_ENROLLED/);
      await assertFails(pair(db, id, uid, active(id, uid), seats(2)));
    }
  });

  await suite.test('invalid callers, closed/full activities and completed enrollments cannot reserve', async () => {
    for (const uid of ['admin', 'professor', 'banned', 'inactive', 'missing', 'bad-assignment']) {
      await assertFails(pair(client(uid), 'denied', uid));
    }
    const anonymous = env.unauthenticatedContext().firestore();
    await assertFails(pair(anonymous, 'denied', student));
    const db = client(student);
    for (const id of ['full', 'cancelled', 'removed', 'first-term-started', 'completed']) {
      await assertFails(pair(db, id, student, active(id, student), seats(id === 'full' ? 3 : 1)));
    }
    await inspect(async (adminDb) => {
      assert.equal((await getDocFromServer(activityDoc(adminDb, 'denied'))).get('reservedSeatCount'), 0);
      assert.equal((await getDocFromServer(activityDoc(adminDb, 'full'))).get('reservedSeatCount'), 2);
    });
  });

  await suite.test('reactivation preserves createdAt, clears notes and advances the revision', async () => {
    const db = client(student);
    await assertFails(pair(db, 'rejoin', student));
    await assertSucceeds(enroll(db, 'rejoin', student));
    const row = await getDocFromServer(signup(db, 'rejoin', student));
    assert.equal(row.get('status'), 'ACTIVE');
    assert.ok(row.get('createdAt').isEqual(old));
    assert.ok(row.get('updatedAt').toMillis() > old.toMillis());
    assert.equal(row.get('cancellationReason'), undefined);
    assert.equal((await getDocFromServer(activityDoc(db, 'rejoin'))).get('reservedSeatCount'), 1);
  });

  await suite.test('one-sided, forged and extraneous writes are denied', async () => {
    const db = client(student);
    const id = 'tamper';
    const ref = signup(db, id, student);
    await assertFails(writeBatch(db).set(ref, active(id, student)).commit());
    await assertFails(writeBatch(db).update(activityDoc(db, id), seats(1)).commit());
    for (const invalid of [seats(0), seats(2), seats(-1), seats(3), { ...seats(1), updatedAt: old },
      { ...seats(1), title: 'Tampered', capacity: 100, startsAt: later }]) {
      await assertFails(pair(db, id, student, active(id, student), invalid));
    }
    for (const invalid of [
      { studentId: highschool }, { status: 'COMPLETED' }, { status: 'CANCELLED' }, { createdAt: old },
      { updatedAt: old }, { cancellationReason: 'Forged' }, { activityId: 'denied' },
      { participantDisplayName: highschool }, { participantDisplayName: null }, { email: 'private@example.invalid' },
    ]) {
      await assertFails(pair(db, id, student, { ...active(id, student), ...invalid }));
    }
    await assertFails(pair(db, id, student, active(id, student), seats(1), doc(db, 'enrollments', 'arbitrary-id')));
    await assertFails(pair(db, id, student, active(id, student), seats(1), signup(db, id, highschool)));
    assert.equal((await getDocFromServer(ref)).exists(), false);
    assert.equal((await getDocFromServer(activityDoc(db, id))).get('reservedSeatCount'), 0);
  });

  await suite.test('management scope and capacity checks cannot bypass signup rules', async () => {
    const id = 'manager';
    if (cloudStage) {
      const db = client(student);
      await assertSucceeds(getDocFromServer(doc(db, 'users', student)));
      await assertFails(getDocFromServer(doc(db, 'users', highschool)));
      await assertSucceeds(getDocFromServer(doc(db, 'schools', 'school-a')));
      await assertFails(writeBatch(db).update(doc(db, 'schools', 'school-a'), {
        archivedAt: serverTimestamp(), archivedFromUpdatedAt: old, updatedAt: serverTimestamp(),
      }).commit());
    }
    const ordinary = client(student);
    await assertFails(writeBatch(ordinary).update(activityDoc(ordinary, id), {
      capacity: 5, updatedAt: serverTimestamp(),
    }).commit());
    for (const uid of ['admin', 'professor']) {
      const db = client(uid);
      await assertSucceeds(writeBatch(db).update(activityDoc(db, id), { capacity: uid === 'admin' ? 3 : 4, updatedAt: serverTimestamp() }).commit());
      await assertFails(writeBatch(db).update(activityDoc(db, id), { capacity: 5, ...seats(3) }).commit());
      await assertFails(pair(db, id, uid, active(id, uid), seats(3)));
    }
    const professor = client('professor');
    await assertFails(writeBatch(professor).update(activityDoc(professor, id), { capacity: 1, updatedAt: serverTimestamp() }).commit());
    const db = client('other-professor');
    await assertFails(writeBatch(db).update(activityDoc(db, id), { capacity: 5, updatedAt: serverTimestamp() }).commit());
    assert.equal((await getDocFromServer(activityDoc(client(student), id))).get('reservedSeatCount'), 2);
    for (const status of ['CANCELLED', 'REMOVED']) {
      await assertSucceeds(writeBatch(professor).update(activityDoc(professor, id), { status, updatedAt: serverTimestamp() }).commit());
    }
  });

  await suite.test('two client transactions read the final free seat and exactly one commits', { timeout: 30_000 }, async () => {
    const id = 'last-seat';
    let arrivals = 0;
    let release;
    const bothRead = new Promise((resolve) => { release = resolve; });
    const ready = async () => {
      if (++arrivals === 2) release();
      await bothRead;
    };
    const results = await Promise.allSettled([
      enroll(client(student), id, student, ready),
      enroll(client(highschool), id, highschool, ready),
    ]);
    assert.equal(arrivals, 2);
    assert.equal(results.filter((result) => result.status === 'fulfilled').length, 1);
    const rejected = results.find((result) => result.status === 'rejected').reason;
    assert.ok(rejected.message === 'FULL' || ['aborted', 'permission-denied'].includes(rejected.code), rejected.message);
    await inspect(async (db) => {
      assert.equal((await getDocFromServer(activityDoc(db, id))).get('reservedSeatCount'), 1);
      const rows = await Promise.all([student, highschool].map((uid) => getDocFromServer(signup(db, id, uid))));
      assert.equal(rows.filter((row) => row.exists() && row.get('status') === 'ACTIVE').length, 1);
    });
  });
});
