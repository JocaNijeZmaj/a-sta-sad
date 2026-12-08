import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import { doc, getDocFromServer, increment, runTransaction, serverTimestamp, Timestamp, writeBatch } from 'firebase/firestore';
import { pairId } from '../../src/pairId.js';

const projectId = 'demo-asta-sad-spark03';
const student = 'student';
const highschool = 'highschool';
const issued = new Timestamp(Math.floor(Date.now() / 1000) - 300, 654321000);
const older = new Timestamp(issued.seconds, issued.nanoseconds - 1000);
const future = Timestamp.fromMillis(Date.now() + 3_600_000);
const later = Timestamp.fromMillis(Date.now() + 7_200_000);
const audit = { createdAt: older, updatedAt: issued };
const activity = {
  schoolId: 'school', authorId: 'admin', title: 'Radionica', description: 'Opis', location: 'Sala',
  startsAt: future, endsAt: later, capacity: 1, reservedSeatCount: 1, cost: 0, type: 'WORKSHOP',
  status: 'PUBLISHED', ...audit,
};
const activityDoc = (db, id) => doc(db, 'activities', id);
const enrollmentDoc = (db, id, uid) => doc(db, 'enrollments', pairId(id, uid));
const active = (id, uid) => ({ activityId: id, studentId: uid, status: 'ACTIVE', ...audit });
const cancellation = (revision = issued, cancellationReason = 'Promena plana') => ({
  status: 'CANCELLED', cancellationReason, cancelledFromUpdatedAt: revision, updatedAt: serverTimestamp(),
});
const seatChange = (delta = -1) => ({ updatedAt: serverTimestamp(), reservedSeatCount: increment(delta) });

function cancel(db, id, uid, revision, note, started) {
  let firstAttempt = true;
  return runTransaction(db, async (tx) => {
    await tx.get(doc(db, 'users', uid));
    const row = await tx.get(enrollmentDoc(db, id, uid));
    if (!row.exists()) throw new Error('MISSING');
    if (started && firstAttempt) {
      firstAttempt = false;
      await started(row);
    }
    if (row.get('status') === 'CANCELLED') return false;
    if (!row.get('updatedAt').isEqual(revision)) throw new Error('STALE_REVISION');
    try {
      const event = await tx.get(activityDoc(db, id));
      if (!event.exists() || event.get('reservedSeatCount') <= 0) throw new Error('INVALID_COUNT');
    } catch (error) {
      if (error.code !== 'permission-denied') throw error;
    }
    tx.update(row.ref, cancellation(revision, note));
    tx.update(activityDoc(db, id), seatChange());
    return true;
  });
}

function pair(db, id, uid, fields = cancellation(), seats = seatChange()) {
  const batch = writeBatch(db);
  batch.update(enrollmentDoc(db, id, uid), fields);
  batch.update(activityDoc(db, id), seats);
  return batch.commit();
}

test('SPARK-03 self-cancellation with Firestore Rules', { timeout: 120_000 }, async (suite) => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId);
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
  const file = process.env.SPARK_CLOUD_ENROLLMENT_RULES === '1'
    ? '../../../firebase/spark-enrollment/firestore.rules' : '../../../firestore.rules';
  const rules = await readFile(new URL(file, import.meta.url), 'utf8');
  const env = await initializeTestEnvironment({ projectId, firestore: { host: '127.0.0.1', port: 8080, rules } });
  suite.after(() => env.cleanup());
  await env.clearFirestore();
  const client = (uid) => env.authenticatedContext(uid).firestore();
  const inspect = (runner) => env.withSecurityRulesDisabled((ctx) => runner(ctx.firestore()));
  await inspect(async (db) => {
    const batch = writeBatch(db);
    batch.set(doc(db, 'schools', 'school'), { name: 'Škola' });
    batch.set(doc(db, 'programs', 'program'), { schoolId: 'school' });
    for (const [uid, role, status, additional] of [
      [student, 'STUDENT', 'ACTIVE', { programId: 'program' }],
      [highschool, 'HIGHSCHOOL_STUDENT', 'ACTIVE', { schoolId: 'school' }],
      ['admin', 'ADMIN', 'ACTIVE', {}], ['professor', 'PROFESSOR', 'ACTIVE', { schoolId: 'school' }],
      ['banned', 'STUDENT', 'BANNED', {}], ['inactive', 'STUDENT', 'INACTIVE', {}],
    ]) {
      batch.set(doc(db, 'users', uid), { displayName: uid, email: uid + '@example.invalid', role, status, ...additional, ...audit });
    }
    for (const [id, uid, patch] of [
      ['student', student, {}], ['highschool', highschool, {}],
      ['cancelled-event', student, { status: 'CANCELLED' }], ['removed-event', highschool, { status: 'REMOVED' }],
      ['stale', student, {}], ['double', student, {}], ['rejoin', student, {}],
      ['tamper', student, {}], ['zero', student, { reservedSeatCount: 0 }],
      ...['admin', 'professor', 'banned', 'inactive', 'missing'].map((uid) => ['denied-' + uid, uid, {}]),
    ]) {
      batch.set(activityDoc(db, id), { ...activity, ...patch });
      batch.set(enrollmentDoc(db, id, uid), active(id, uid));
    }
    await batch.commit();
  });

  await suite.test('both owners can cancel and unpublished activity documents stay private', async () => {
    for (const [id, uid, unpublished] of [[student, student, false], [highschool, highschool, false],
      ['cancelled-event', student, true], ['removed-event', highschool, true]]) {
      const db = client(uid);
      if (unpublished) await assertFails(getDocFromServer(activityDoc(db, id)));
      assert.equal(await assertSucceeds(cancel(db, id, uid, issued)), true);
      const row = await getDocFromServer(enrollmentDoc(db, id, uid));
      assert.equal(row.get('studentId'), uid);
      assert.equal(row.get('activityId'), id);
      assert.equal(row.get('status'), 'CANCELLED');
      assert.equal(row.get('cancellationReason'), 'Promena plana');
      assert.ok(row.get('createdAt').isEqual(older));
      assert.ok(row.get('cancelledFromUpdatedAt').isEqual(issued));
      await inspect(async (adminDb) => {
        const event = await getDocFromServer(activityDoc(adminDb, id));
        assert.equal(event.get('reservedSeatCount'), 0);
        assert.ok(event.get('updatedAt').isEqual(row.get('updatedAt')));
      });
    }
  });

  await suite.test('rejects unauthorized roles, profiles, and cross-user cancellation', async () => {
    for (const uid of ['admin', 'professor', 'banned', 'inactive', 'missing']) {
      await assertFails(pair(client(uid), 'denied-' + uid, uid));
    }
    await assertFails(pair(client(highschool), 'tamper', student));
    await assertFails(pair(env.unauthenticatedContext().firestore(), 'tamper', student));
  });

  await suite.test('rejects stale revisions, invalid reasons and incomplete or forged writes', async () => {
    const db = client(student);
    await assert.rejects(cancel(db, 'stale', student, older), /STALE_REVISION/);
    await assertFails(pair(db, 'stale', student, cancellation(older)));
    const id = 'tamper';
    const row = enrollmentDoc(db, id, student);
    await assertFails(writeBatch(db).update(row, cancellation()).commit());
    await assertFails(writeBatch(db).update(activityDoc(db, id), seatChange()).commit());
    const { cancellationReason, ...withoutReason } = cancellation();
    for (const fields of [
      withoutReason, cancellation(issued, ''), cancellation(issued, ' \t '), cancellation(issued, 'a'.repeat(1001)),
      { ...cancellation(), studentId: highschool }, { ...cancellation(), activityId: 'stale' },
      { ...cancellation(), createdAt: issued }, { ...cancellation(), updatedAt: issued },
      { ...cancellation(), status: 'COMPLETED' }, { ...cancellation(), completionNote: 'Forged' },
    ]) await assertFails(pair(db, id, student, fields));
    for (const patch of [seatChange(-2), seatChange(0), seatChange(1), { ...seatChange(), capacity: 2 }]) {
      await assertFails(pair(db, id, student, cancellation(), patch));
    }
    await assertFails(pair(db, 'zero', student));
    assert.equal((await getDocFromServer(activityDoc(db, id))).get('reservedSeatCount'), 1);
    assert.equal((await getDocFromServer(activityDoc(db, 'zero'))).get('reservedSeatCount'), 0);
  });

  await suite.test('two concurrent cancellations release one seat and preserve the winning reason', async () => {
    const id = 'double';
    const db = client(student);
    let arrived = 0;
    let unlock;
    const ready = new Promise((resolve) => { unlock = resolve; });
    const rendezvous = async () => {
      if (++arrived === 2) unlock();
      await ready;
    };
    const notes = ['Prvi razlog', 'Drugi razlog'];
    const results = await Promise.allSettled(notes.map((note) => cancel(db, id, student, issued, note, rendezvous)));
    const commits = results.map((result) => result.status === 'fulfilled' && result.value === true);
    assert.equal(commits.filter(Boolean).length, 1);
    const loser = results[commits.indexOf(false)];
    if (loser.status === 'rejected') assert.equal(loser.reason.code, 'permission-denied');
    assert.equal(arrived, 2);
    assert.equal(await cancel(db, id, student, issued, 'Kasni zahtev'), false);
    const row = await getDocFromServer(enrollmentDoc(db, id, student));
    assert.equal(row.get('cancellationReason'), notes[commits.indexOf(true)]);
    assert.equal((await getDocFromServer(activityDoc(db, id))).get('reservedSeatCount'), 0);
  });

  await suite.test('a delayed cancellation cannot release a re-enrolled seat', async () => {
    const db = client(student);
    const id = 'rejoin';
    await assertSucceeds(cancel(db, id, student, issued));
    let signalRead;
    let releaseCancel;
    const cancelRead = new Promise((resolve) => { signalRead = resolve; });
    const rejoined = new Promise((resolve) => { releaseCancel = resolve; });
    const delayed = cancel(db, id, student, issued, 'Kasni zahtev', async (row) => {
      assert.equal(row.get('status'), 'CANCELLED');
      signalRead();
      await rejoined;
    }).then((result) => ({ result }), (error) => ({ error }));
    await cancelRead;
    try {
      const batch = writeBatch(db);
      batch.set(enrollmentDoc(db, id, student), { ...active(id, student), updatedAt: serverTimestamp() });
      batch.update(activityDoc(db, id), seatChange(1));
      await assertSucceeds(batch.commit());
    } finally {
      releaseCancel();
    }
    const outcome = await delayed;
    assert.ok(outcome.result === false || outcome.error?.message === 'STALE_REVISION');
    await assertFails(pair(db, id, student, cancellation()));
    const row = await getDocFromServer(enrollmentDoc(db, id, student));
    assert.equal(row.get('status'), 'ACTIVE');
    assert.equal(row.get('cancelledFromUpdatedAt'), undefined);
    assert.equal((await getDocFromServer(activityDoc(db, id))).get('reservedSeatCount'), 1);
  });
});
