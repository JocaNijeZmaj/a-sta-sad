import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import { doc, getDocFromServer, increment, runTransaction, serverTimestamp, Timestamp, writeBatch } from 'firebase/firestore';
import { pairId } from '../../src/pairId.js';

const projectId = 'demo-asta-sad-spark04';
const student = 'student';
const highschool = 'highschool';
const now = Math.floor(Date.now() / 1000);
const issued = new Timestamp(now - 3600, 123456000);
const older = new Timestamp(issued.seconds, issued.nanoseconds - 1000);
const startsAt = new Timestamp(now - 3000, 0);
const firstEnd = new Timestamp(now - 2500, 0);
const lastStart = new Timestamp(now - 2000, 0);
const ended = new Timestamp(now - 1800, 0);
const future = new Timestamp(now + 3600, 0);
const audit = { createdAt: older, updatedAt: issued };
const activity = {
  schoolId: 'school', authorId: 'admin', title: 'Radionica', description: 'Opis', location: 'Sala',
  startsAt, endsAt: ended, capacity: 2, reservedSeatCount: 1, cost: 0, type: 'WORKSHOP',
  status: 'PUBLISHED', ...audit,
};
const schedule = (endsAt) => [
  { id: 'first', startsAt, endsAt: firstEnd },
  { id: 'last', startsAt: lastStart, endsAt },
];
const activityDoc = (db, id) => doc(db, 'activities', id);
const enrollmentDoc = (db, id, uid) => doc(db, 'enrollments', pairId(id, uid));
const completion = (revision = issued) => ({
  status: 'COMPLETED', completedFromUpdatedAt: revision, updatedAt: serverTimestamp(),
});

function commit(db, id, uid, action, afterRead) {
  let firstAttempt = true;
  return runTransaction(db, async (tx) => {
    await tx.get(doc(db, 'users', uid));
    const row = await tx.get(enrollmentDoc(db, id, uid));
    const event = await tx.get(activityDoc(db, id));
    if (!event.exists() || !row.exists() || row.get('status') !== 'ACTIVE' ||
        !row.get('updatedAt').isEqual(issued)) throw new Error('STALE_REVISION');
    if (firstAttempt && afterRead) {
      firstAttempt = false;
      await afterRead();
    }
    if (action === 'complete') {
      tx.update(row.ref, { ...completion(), completionNote: 'Utisci' });
    } else {
      tx.update(row.ref, {
        status: 'CANCELLED', cancelledFromUpdatedAt: issued,
        cancellationReason: 'Promena plana', updatedAt: serverTimestamp(),
      });
      tx.update(event.ref, { reservedSeatCount: increment(-1), updatedAt: serverTimestamp() });
    }
    return action;
  });
}

test('SPARK-04 self-completion through Firestore Rules', { timeout: 120_000 }, async (suite) => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId);
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
  const file = process.env.SPARK_CLOUD_ENROLLMENT_RULES === '1'
    ? '../../../firebase/spark-enrollment/firestore.rules' : '../../../firestore.rules';
  const rules = await readFile(new URL(file, import.meta.url), 'utf8');
  const env = await initializeTestEnvironment({ projectId, firestore: { host: '127.0.0.1', port: 8080, rules } });
  suite.after(() => env.cleanup());
  await env.clearFirestore();
  const client = (uid) => env.authenticatedContext(uid, { role: 'ADMIN' }).firestore();
  const inspect = (run) => env.withSecurityRulesDisabled((ctx) => run(ctx.firestore()));

  await inspect(async (db) => {
    const batch = writeBatch(db);
    batch.set(doc(db, 'schools', 'school'), { name: 'Škola' });
    batch.set(doc(db, 'programs', 'program'), { schoolId: 'school' });
    for (const [uid, role, status, assignment] of [
      [student, 'STUDENT', 'ACTIVE', { programId: 'program' }],
      [highschool, 'HIGHSCHOOL_STUDENT', 'ACTIVE', { schoolId: 'school' }],
      ['admin', 'ADMIN', 'ACTIVE', {}], ['professor', 'PROFESSOR', 'ACTIVE', { schoolId: 'school' }],
      ['banned', 'STUDENT', 'BANNED', {}], ['inactive', 'STUDENT', 'INACTIVE', {}],
    ]) {
      batch.set(doc(db, 'users', uid), { displayName: uid, email: uid + '@example.invalid', role, status, ...assignment, ...audit });
    }
    for (const [id, uid, overrides = {}, enrollmentStatus = 'ACTIVE'] of [
      ['legacy', student], ['multi', highschool, { timeSlots: schedule(ended) }],
      ['early', student, { endsAt: future, timeSlots: schedule(future) }],
      ['inconsistent-end', student, { timeSlots: schedule(future) }],
      ['cancelled-activity', student, { status: 'CANCELLED' }], ['removed-activity', student, { status: 'REMOVED' }],
      ['zero', student, { reservedSeatCount: 0 }],
      ['cancelled-row', student, { reservedSeatCount: 0 }, 'CANCELLED'],
      ['tamper', student], ['race', student], ['double', highschool],
      ...['admin', 'professor', 'banned', 'inactive', 'missing'].map((uid) => ['denied-' + uid, uid]),
    ]) {
      batch.set(activityDoc(db, id), { ...activity, ...overrides });
      batch.set(enrollmentDoc(db, id, uid), { activityId: id, studentId: uid, status: enrollmentStatus, ...audit });
    }
    await batch.commit();
  });

  const update = (db, id, uid, patch = completion()) =>
    writeBatch(db).update(enrollmentDoc(db, id, uid), patch).commit();

  await suite.test('student legacy and high-school multi-term completion retain the full activity', async () => {
    for (const [id, uid, note] of [['legacy', student, undefined], ['multi', highschool, 'Završena radionica']]) {
      const db = client(uid);
      const before = (await getDocFromServer(activityDoc(db, id))).data();
      await assertSucceeds(update(db, id, uid, note ? { ...completion(), completionNote: note } : completion()));
      const row = await getDocFromServer(enrollmentDoc(db, id, uid));
      assert.equal(row.get('status'), 'COMPLETED');
      assert.equal(row.get('completionNote'), note);
      assert.equal(row.get('studentId'), uid);
      assert.equal(row.get('activityId'), id);
      assert.ok(row.get('createdAt').isEqual(older));
      assert.ok(row.get('completedFromUpdatedAt').isEqual(issued));
      assert.ok(row.get('updatedAt').toMillis() > issued.toMillis());
      assert.deepEqual((await getDocFromServer(activityDoc(db, id))).data(), before);
      await assertFails(update(db, id, uid, { ...completion(row.get('updatedAt')), completionNote: 'Overwrite' }));
      assert.equal((await getDocFromServer(row.ref)).get('completionNote'), note);
    }
  });

  await suite.test('server rejects early completion, contradictory schedule, unpublished activity and invalid status', async () => {
    const db = client(student);
    for (const id of ['early', 'inconsistent-end', 'cancelled-activity', 'removed-activity', 'zero', 'cancelled-row']) {
      await assertFails(update(db, id, student));
    }
  });

  await suite.test('only the current active eligible owner can complete', async () => {
    for (const uid of ['admin', 'professor', 'banned', 'inactive', 'missing']) {
      await assertFails(update(client(uid), 'denied-' + uid, uid));
    }
    await assertFails(update(client(highschool), 'tamper', student));
    await assertFails(update(env.unauthenticatedContext().firestore(), 'tamper', student));
  });

  await suite.test('stale revisions, forged audit or protected fields and invalid notes are denied', async () => {
    const db = client(student);
    const { completedFromUpdatedAt, ...missingRevision } = completion();
    for (const patch of [
      completion(older), missingRevision,
      { ...completion(), studentId: highschool }, { ...completion(), activityId: 'legacy' },
      { ...completion(), createdAt: issued }, { ...completion(), updatedAt: issued },
      { ...completion(), cancellationReason: 'forged' }, { ...completion(), cancelledFromUpdatedAt: issued },
      ...[null, '', '  ', ' leading', 7, 'a'.repeat(1001)].map((completionNote) => ({ ...completion(), completionNote })),
    ]) await assertFails(update(db, 'tamper', student, patch));

    for (const delta of [-1, 0, 1]) {
      const batch = writeBatch(db);
      batch.update(enrollmentDoc(db, 'tamper', student), completion());
      batch.update(activityDoc(db, 'tamper'), { reservedSeatCount: increment(delta), updatedAt: serverTimestamp() });
      await assertFails(batch.commit());
    }
    assert.equal((await getDocFromServer(enrollmentDoc(db, 'tamper', student))).get('status'), 'ACTIVE');
    assert.equal((await getDocFromServer(activityDoc(db, 'tamper'))).get('reservedSeatCount'), 1);
  });

  await suite.test('concurrent completion and cancellation have one winner and the correct seat count', async () => {
    for (const [id, uid, actions] of [['race', student, ['complete', 'cancel']], ['double', highschool, ['complete', 'complete']]]) {
      const db = client(uid);
      let arrived = 0;
      let release;
      const ready = new Promise((resolve) => { release = resolve; });
      const rendezvous = async () => {
        if (++arrived === 2) release();
        await ready;
      };
      const results = await Promise.allSettled(actions.map((action) => commit(db, id, uid, action, rendezvous)));
      const winners = results.filter((result) => result.status === 'fulfilled');
      assert.equal(arrived, 2);
      assert.equal(winners.length, 1, JSON.stringify(results));
      const rejected = results.find((result) => result.status === 'rejected').reason;
      assert.ok(rejected.message === 'STALE_REVISION' || ['aborted', 'permission-denied'].includes(rejected.code));
      const completed = winners[0].value === 'complete';
      const row = await getDocFromServer(enrollmentDoc(db, id, uid));
      assert.equal(row.get('status'), completed ? 'COMPLETED' : 'CANCELLED');
      assert.equal(row.get('completionNote'), completed ? 'Utisci' : undefined);
      assert.equal((await getDocFromServer(activityDoc(db, id))).get('reservedSeatCount'), completed ? 1 : 0);
    }
  });
});
