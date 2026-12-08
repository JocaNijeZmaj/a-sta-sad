import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import { deleteField, doc, getDocFromServer, increment, runTransaction, serverTimestamp, Timestamp, writeBatch } from 'firebase/firestore';
import { pairId } from '../../src/pairId.js';

const projectId = 'demo-asta-sad-spark06';
const student = 'student';
const second = 'highschool';
const organizerReason = 'Prijavu je otkazao organizator aktivnosti.';
const now = Math.floor(Date.now() / 1000);
const issued = new Timestamp(now - 3600, 654321000);
const older = new Timestamp(issued.seconds, issued.nanoseconds - 1000);
const old = new Timestamp(now - 7200, 0);
const ended = new Timestamp(now - 1800, 0);
const future = new Timestamp(now + 3600, 0);
const later = new Timestamp(now + 7200, 0);
const audit = { createdAt: older, updatedAt: issued };
const activity = {
  schoolId: 'one', authorId: 'admin', title: 'Radionica', description: 'Opis',
  location: 'Sala', startsAt: old, endsAt: ended, capacity: 2, reservedSeatCount: 1,
  status: 'PUBLISHED', cost: 0, type: 'WORKSHOP', ...audit,
};
const event = (db, id) => doc(db, 'activities', id);
const enrollment = (db, id, uid = student) => doc(db, 'enrollments', pairId(id, uid));
const proof = (db, id) => doc(db, '_rosterRemovals', id);
const seats = (delta = -1) => ({ reservedSeatCount: increment(delta), updatedAt: serverTimestamp() });
const cancel = (revision = issued, reason = organizerReason) => ({
  status: 'CANCELLED', cancellationReason: reason, cancelledFromUpdatedAt: revision, updatedAt: serverTimestamp(),
});
const marker = (id, uid = student) => ({ enrollmentId: pairId(id, uid), updatedAt: serverTimestamp() });

function removalBatch(db, id, { patch = cancel(), counter = seats(), witness = marker(id), uid = student } = {}) {
  const batch = writeBatch(db);
  if (patch) batch.update(enrollment(db, id, uid), patch);
  if (counter) batch.update(event(db, id), counter);
  if (witness) batch.set(proof(db, id), witness);
  return batch.commit();
}

function transition(db, id, actor, action, { revision = issued, onRead } = {}) {
  let initial = true;
  return runTransaction(db, async (tx) => {
    await tx.get(doc(db, 'users', actor));
    const activitySnapshot = await tx.get(event(db, id));
    const row = await tx.get(enrollment(db, id, action === 'signup' ? second : student));
    if (initial && onRead) {
      initial = false;
      await onRead();
    }

    if (action === 'capacity') {
      if (activitySnapshot.get('reservedSeatCount') > 1) throw new Error('CAPACITY_BELOW_RESERVATIONS');
      tx.update(activitySnapshot.ref, { capacity: 1, updatedAt: serverTimestamp() });
      return action;
    }
    if (action === 'signup') {
      if (activitySnapshot.get('reservedSeatCount') >= activitySnapshot.get('capacity')) throw new Error('FULL');
      tx.set(row.ref, { activityId: id, studentId: second, status: 'ACTIVE', createdAt: serverTimestamp(), updatedAt: serverTimestamp() });
      tx.update(activitySnapshot.ref, seats(1));
      return action;
    }
    if (!row.exists() || row.get('status') !== 'ACTIVE' || !row.get('updatedAt').isEqual(revision)) {
      throw new Error('STALE_OR_CLOSED');
    }
    if (action === 'complete') {
      tx.update(row.ref, {
        status: 'COMPLETED', completedFromUpdatedAt: revision, completionNote: 'Sačuvaj utiske',
        updatedAt: serverTimestamp(),
      });
    } else {
      tx.update(row.ref, cancel(revision, action === 'remove' ? organizerReason : 'Lični razlog'));
      tx.update(activitySnapshot.ref, seats());
      if (action === 'remove') tx.set(proof(db, id), marker(id));
    }
    return action;
  });
}

function barrier() {
  let arrivals = 0;
  let unlock;
  const ready = new Promise((resolve) => { unlock = resolve; });
  return async () => {
    if (++arrivals === 2) unlock();
    await ready;
  };
}

test('SPARK-06 manager removal through Firestore Rules', { timeout: 120_000 }, async (suite) => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId);
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
  const cloud = process.env.SPARK_CLOUD_ENROLLMENT_RULES === '1';
  const rules = await readFile(new URL(cloud ? '../../../firebase/spark-enrollment/firestore.rules' :
    '../../../firestore.rules', import.meta.url), 'utf8');
  const env = await initializeTestEnvironment({ projectId, firestore: { host: '127.0.0.1', port: 8080, rules } });
  suite.after(() => env.cleanup());
  const client = (uid) => env.authenticatedContext(uid, { role: 'ADMIN' }).firestore();
  const inspect = (run) => env.withSecurityRulesDisabled((context) => run(context.firestore()));
  await inspect(async (db) => {
    const batch = writeBatch(db);
    for (const id of ['one', 'two']) batch.set(doc(db, 'schools', id), { name: id });
    batch.set(doc(db, 'programs', 'program'), { schoolId: 'one' });
    for (const [uid, role, status, assignment] of [
      ['admin', 'ADMIN', 'ACTIVE', { programId: 'program' }],
      ['professor', 'PROFESSOR', 'ACTIVE', { schoolId: 'one', programId: 'program' }],
      ['banned', 'ADMIN', 'BANNED', {}], ['inactive', 'ADMIN', 'INACTIVE', {}],
      [student, 'STUDENT', 'ACTIVE', {}], [second, 'HIGHSCHOOL_STUDENT', 'ACTIVE', {}],
    ]) {
      batch.set(doc(db, 'users', uid), { role, status, displayName: uid, email: uid + '@example.invalid', ...audit, ...assignment });
    }
    for (const [id, patch = {}, status = 'ACTIVE'] of [
      ['own'], ['across', { schoolId: 'two' }], ['across-denied', { schoolId: 'two' }],
      ['removed', { status: 'REMOVED' }],
      ['denied'], ['completed', {}, 'COMPLETED'], ['stale'], ['tamper'],
      ['zero', { reservedSeatCount: 0 }], ['duplicate'], ['self-race'], ['completion-race'],
      ['rejoin', { startsAt: future, endsAt: later }], ['signup-race', { startsAt: future, endsAt: later }],
      ['capacity-race'],
    ]) {
      batch.set(event(db, id), { ...activity, ...patch });
      batch.set(enrollment(db, id), {
        activityId: id, studentId: student, status, participantDisplayName: 'Učesnik',
        ...audit, ...(status === 'COMPLETED' ? { completionNote: 'Istorija' } : {}),
      });
    }
    batch.set(enrollment(db, 'tamper', second), { activityId: 'tamper', studentId: second, status: 'ACTIVE', ...audit });
    await batch.commit();
  });

  async function result(id) {
    let value;
    await inspect(async (db) => {
      const [row, item] = await Promise.all([getDocFromServer(enrollment(db, id)), getDocFromServer(event(db, id))]);
      value = { row: row.data(), event: item.data() };
    });
    return value;
  }

  await suite.test('eligible managers remove canonically, preserve notes and use a private marker', async () => {
    for (const [uid, id] of [['admin', 'across'], ['professor', 'own'], ['professor', 'removed']]) {
      const db = client(uid);
      assert.equal(await assertSucceeds(transition(db, id, uid, 'remove')), 'remove');
      const outcome = await result(id);
      assert.equal(outcome.row.status, 'CANCELLED');
      assert.equal(outcome.row.cancellationReason, organizerReason);
      assert.equal(outcome.row.studentId, student);
      assert.equal(outcome.row.participantDisplayName, 'Učesnik');
      assert.ok(outcome.row.createdAt.isEqual(older));
      assert.ok(outcome.row.cancelledFromUpdatedAt.isEqual(issued));
      assert.equal(outcome.event.reservedSeatCount, 0);
      assert.ok(outcome.event.updatedAt.isEqual(outcome.row.updatedAt));
      assert.equal(outcome.event.enrollmentId, undefined);
      await assertFails(getDocFromServer(proof(db, id)));
      await assertFails(getDocFromServer(proof(client(student), id)));
    }
  });

  await suite.test('wrong-school, inactive, unprivileged, completed and stale attempts are denied', async () => {
    await assertFails(removalBatch(client('professor'), 'across-denied'));
    for (const uid of [student, second, 'banned', 'inactive', 'missing']) {
      await assertFails(removalBatch(client(uid), 'denied'));
    }
    await assertFails(removalBatch(env.unauthenticatedContext().firestore(), 'denied'));
    const db = client('admin');
    await assertFails(removalBatch(db, 'completed'));
    assert.equal((await result('completed')).row.completionNote, 'Istorija');
    await assertFails(removalBatch(db, 'stale', { patch: cancel(older) }));
    await assertFails(removalBatch(db, 'zero'));
  });

  await suite.test('only a correctly paired three-document write can release a seat', async () => {
    const db = client('professor');
    const id = 'tamper';
    for (const parts of [
      { witness: null }, { counter: null }, { patch: null },
      { witness: null, patch: null }, { counter: null, witness: null },
      { counter: seats(-2) }, { counter: seats(1) }, { counter: { ...seats(), capacity: 10 } },
      { patch: { ...cancel(), studentId: second } }, { patch: { ...cancel(), activityId: 'own' } },
      { patch: { ...cancel(), status: 'COMPLETED' } }, { patch: { ...cancel(), completionNote: 'Forged' } },
      { patch: { ...cancel(), createdAt: issued } }, { patch: cancel(issued, 'Forged reason') },
      { witness: marker(id, second) }, { witness: marker('own') }, { witness: { ...marker(id), updatedAt: issued } },
    ]) await assertFails(removalBatch(db, id, parts));

    const extraTarget = writeBatch(db);
    extraTarget.update(enrollment(db, id), cancel());
    extraTarget.update(enrollment(db, id, second), cancel());
    extraTarget.update(event(db, id), seats());
    extraTarget.set(proof(db, id), marker(id));
    await assertFails(extraTarget.commit());
    assert.equal((await result(id)).event.reservedSeatCount, 1);
  });

  await suite.test('manager races with another manager, self-cancellation and completion commit once', async () => {
    for (const [id, actor, action] of [
      ['duplicate', 'admin', 'remove'], ['self-race', student, 'cancel'], ['completion-race', student, 'complete'],
    ]) {
      const onRead = barrier();
      const results = await Promise.allSettled([
        transition(client('professor'), id, 'professor', 'remove', { onRead }),
        transition(client(actor), id, actor, action, { onRead }),
      ]);
      const winners = results.filter((item) => item.status === 'fulfilled');
      assert.equal(winners.length, 1, JSON.stringify(results));
      const winner = winners[0].value;
      const outcome = await result(id);
      assert.equal(outcome.event.reservedSeatCount, winner === 'complete' ? 1 : 0);
      assert.equal(outcome.row.status, winner === 'complete' ? 'COMPLETED' : 'CANCELLED');
      assert.equal(outcome.row.cancellationReason, winner === 'remove' ? organizerReason : winner === 'cancel' ? 'Lični razlog' : undefined);
      assert.equal(outcome.row.completionNote, winner === 'complete' ? 'Sačuvaj utiske' : undefined);
      await assertFails(removalBatch(client('professor'), id, { patch: cancel(outcome.row.updatedAt) }));
    }
  });

  await suite.test('delayed removal cannot target a later re-enrollment revision', async () => {
    let read;
    let release;
    const hasRead = new Promise((resolve) => { read = resolve; });
    const rejoined = new Promise((resolve) => { release = resolve; });
    const stale = transition(client('professor'), 'rejoin', 'professor', 'remove', {
      onRead: async () => { read(); await rejoined; },
    }).then(() => 'unexpected success', (error) => error.code ?? error.message);
    await hasRead;
    try {
      await transition(client('admin'), 'rejoin', 'admin', 'remove');
      const db = client(student);
      await assertSucceeds(writeBatch(db)
        .update(enrollment(db, 'rejoin'), {
          status: 'ACTIVE', cancellationReason: deleteField(), cancelledFromUpdatedAt: deleteField(), updatedAt: serverTimestamp(),
          participantDisplayName: student,
        })
        .update(event(db, 'rejoin'), seats(1)).commit());
    } finally {
      release();
    }
    assert.ok(['STALE_OR_CLOSED', 'aborted', 'permission-denied'].includes(await stale));
    await assertFails(removalBatch(client('professor'), 'rejoin'));
    assert.equal((await result('rejoin')).row.status, 'ACTIVE');
    assert.equal((await result('rejoin')).event.reservedSeatCount, 1);
  });

  await suite.test('manager removal stays consistent with concurrent signup and capacity edits', async () => {
    for (const [id, actor, action] of [['signup-race', second, 'signup'], ...(cloud ? [] : [['capacity-race', 'admin', 'capacity']])]) {
      const onRead = barrier();
      const [remove, other] = await Promise.allSettled([
        transition(client('professor'), id, 'professor', 'remove', { onRead }),
        transition(client(actor), id, actor, action, { onRead }),
      ]);
      assert.equal(remove.status, 'fulfilled', JSON.stringify(remove));
      const outcome = await result(id);
      assert.equal(outcome.row.status, 'CANCELLED');
      assert.equal(outcome.event.reservedSeatCount, action === 'signup' && other.status === 'fulfilled' ? 1 : 0);
      assert.ok(outcome.event.reservedSeatCount <= outcome.event.capacity);
    }
  });
});
