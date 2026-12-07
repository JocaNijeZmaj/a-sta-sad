import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import { deleteField, doc, getDocFromServer, increment, runTransaction, serverTimestamp, Timestamp, updateDoc, writeBatch } from 'firebase/firestore';
import { pairId } from '../../src/pairId.js';

const projectId = 'demo-asta-sad-spark09';
const now = Math.floor(Date.now() / 1000);
const at = (seconds) => new Timestamp(now + seconds, 0);
const revision = new Timestamp(now - 86_400, 123456000);
const audit = { createdAt: at(-90_000), updatedAt: revision };
const term = (id, start, end) => ({ id, startsAt: at(start), endsAt: at(end) });
const legacy = term('legacy', 1000, 2000);
const future = term('term-a', 3000, 4000);
const past = term('term-b', -5000, -4000);
const ref = (db, id) => doc(db, 'activities', id);
const row = (db, id, uid) => doc(db, 'enrollments', pairId(id, uid));
const patch = (terms, expected, extra = {}) => ({
  timeSlots: terms, startsAt: terms[0]?.startsAt ?? legacy.startsAt, endsAt: terms.at(-1)?.endsAt ?? legacy.endsAt,
  schedulePreviousUpdatedAt: expected, updatedAt: serverTimestamp(), ...extra,
});
const stages = ['first', 'middle', 'last'];
function stageSchedule(batch, db, id, terms, expected, extra = {}, skip) {
  batch.update(ref(db, id), patch(terms, expected, extra));
  for (const part of stages) {
    if (part === skip) continue;
    batch.set(doc(db, 'activities', id, 'scheduleChecks', part), {
      updatedAt: serverTimestamp(), ...(part === 'first' ? { ids: terms.map(term => term.id) } : {}),
    });
  }
}
const participant = 'student';

function enroll(db, id, uid = participant) {
  const batch = writeBatch(db);
  batch.set(row(db, id, uid), {
    activityId: id, studentId: uid, status: 'ACTIVE',
    createdAt: serverTimestamp(), updatedAt: serverTimestamp(), participantDisplayName: uid,
  });
  batch.update(ref(db, id), { reservedSeatCount: increment(1), updatedAt: serverTimestamp() });
  return batch.commit();
}

test('bounded activity scheduling with actual Firestore Rules', { timeout: 120_000 }, async (suite) => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId);
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
  const file = process.env.SPARK_CLOUD_ENROLLMENT_RULES === '1'
    ? '../../../firebase/spark-enrollment/firestore.rules' : '../../../firestore.rules';
  const rules = await readFile(new URL(file, import.meta.url), 'utf8');
  const env = await initializeTestEnvironment({ projectId, firestore: { host: '127.0.0.1', port: 8080, rules } });
  suite.after(() => env.cleanup());
  const client = (uid) => env.authenticatedContext(uid).firestore();
  const admin = client('admin');
  const professor = client('professor');
  const student = client(participant);
  const highschool = client('highschool');
  const anonymous = env.unauthenticatedContext().firestore();
  const snapshot = (db, id) => getDocFromServer(ref(db, id));
  const schedule = (db, id, terms, expected = revision, extra = {}, skip) => {
    const batch = writeBatch(db);
    stageSchedule(batch, db, id, terms, expected, extra, skip);
    return batch.commit();
  };

  await env.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    const batch = writeBatch(db);
    for (const id of ['school-a', 'school-b']) batch.set(doc(db, 'schools', id), { name: id });
    batch.set(doc(db, 'programs', 'program'), { schoolId: 'school-a' });
    for (const [uid, role, status = 'ACTIVE', extras = {}] of [
      ['admin', 'ADMIN'], ['professor', 'PROFESSOR', 'ACTIVE', { schoolId: 'school-a', programId: 'program' }],
      [participant, 'STUDENT'], ['highschool', 'HIGHSCHOOL_STUDENT'],
      ['banned', 'ADMIN', 'BANNED'], ['inactive', 'ADMIN', 'INACTIVE'],
      ['bad-school', 'PROFESSOR', 'ACTIVE', { schoolId: 'missing' }],
    ]) {
      batch.set(doc(db, 'users', uid), { role, status, displayName: uid, email: uid + '@example.invalid', ...audit, ...extras });
    }
    for (const [id, extra] of [
      ['own', {}], ['other', { schoolId: 'school-b' }], ['removed', { status: 'REMOVED' }],
      ['cancelled', { status: 'CANCELLED' }], ['invalid', {}], ['max', {}], ['race', {}],
      ['gates', { reservedSeatCount: 2 }], ['enroll-race', {}], ['cutoff-race', {}],
    ]) batch.set(ref(db, id), {
      authorId: 'professor', schoolId: 'school-a', title: 'Radionica', description: 'Opis', type: 'WORKSHOP',
      startsAt: legacy.startsAt, endsAt: legacy.endsAt, status: 'PUBLISHED', capacity: 3, reservedSeatCount: 0,
      visitCount: 7, cost: 0, location: 'Škola', ...audit, ...extra,
    });
    for (const [uid, status] of [[participant, 'ACTIVE'], ['historical', 'COMPLETED'], ['cancelled-participant', 'CANCELLED']]) {
      batch.set(row(db, 'gates', uid), { activityId: 'gates', studentId: uid, status, ...audit });
    }
    await batch.commit();
  });

  await suite.test('own-school professor and global admin migrate, edit and remove terms while preserving IDs', async () => {
    assert.equal((await snapshot(admin, 'own')).get('timeSlots'), undefined);
    await assertSucceeds(schedule(professor, 'own', [legacy, future]));
    const first = await snapshot(admin, 'own');
    assert.deepEqual(first.get('timeSlots'), [legacy, future]);
    assert.ok(first.get('schedulePreviousUpdatedAt').isEqual(revision));
    const adjusted = term('term-a', 3500, 4500);
    await assertSucceeds(schedule(professor, 'own', [legacy, adjusted], first.get('updatedAt')));
    const second = await snapshot(admin, 'own');
    assert.deepEqual(second.get('timeSlots'), [legacy, adjusted]);
    await assertSucceeds(schedule(admin, 'own', [adjusted], second.get('updatedAt')));
    const after = await snapshot(admin, 'own');
    assert.deepEqual(after.get('timeSlots'), [adjusted]);
    assert.equal(after.get('visitCount'), 7);
    assert.equal(after.get('reservedSeatCount'), 0);
    assert.equal(after.get('authorId'), 'professor');
    assert.ok(after.get('createdAt').isEqual(audit.createdAt));
    await assertSucceeds(schedule(admin, 'other', [future]));
    await assertSucceeds(schedule(professor, 'cancelled', [past]));
    await assertFails(schedule(admin, 'removed', [future]));
  });

  await suite.test('other-school, ineligible, missing, and unauthenticated callers are denied', async () => {
    const other = await snapshot(admin, 'other');
    await assertFails(schedule(professor, 'other', [past], other.get('updatedAt')));
    for (const db of [student, highschool, client('banned'), client('inactive'), client('missing'), client('bad-school'), anonymous]) {
      await assertFails(schedule(db, 'invalid', [legacy, future]));
    }
  });

  await suite.test('24 terms, including touching endpoints, fit Rules limits and all positions are validated', async () => {
    const terms = Array.from({ length: 24 }, (_, index) => term('id-' + index, 100 + index * 10, 110 + index * 10));
    await assertFails(schedule(professor, 'max', [...terms, term('extra', 400, 410)]));
    await assertFails(schedule(professor, 'max', terms.map((slot, i) => i === 23 ? { ...slot, id: terms[0].id } : slot)));
    await assertFails(schedule(professor, 'max', terms.map((slot, i) => i === 18 ? { ...slot, endsAt: at(500) } : slot)));
    await assertSucceeds(schedule(professor, 'max', terms));
    assert.deepEqual((await snapshot(admin, 'max')).get('timeSlots'), terms);
  });

  await suite.test('invalid ranges, fields, bounds, timestamps, IDs, and protected updates are rejected', async () => {
    for (const terms of [
      [], [term('same-time', 300, 300)], [term('same', 300, 310), term('same', 320, 330)],
      [future, legacy], [legacy, term('overlap', 1900, 2100)], [{ ...legacy, endsAt: 8 }],
      [{ ...legacy, timezone: 'Europe/Belgrade' }],
      ...['', '.', '..', 'a/b', ' x', 'a\x00b', '__reserved__', 'ć'.repeat(751)].map(id => [{ ...legacy, id }]),
    ]) await assertFails(schedule(admin, 'invalid', terms));
    for (const fields of [
      { startsAt: at(-1) }, { endsAt: at(5000) }, { reservedSeatCount: 1 }, { capacity: 9 },
      { schoolId: 'school-b' }, { authorId: 'admin' }, { createdAt: serverTimestamp() },
      { updatedAt: at(5000) }, { visitCount: deleteField() }, { status: 'REMOVED' },
      { schedulePreviousUpdatedAt: deleteField() },
    ]) await assertFails(schedule(admin, 'invalid', [legacy, future], revision, fields));
    const combined = writeBatch(admin);
    stageSchedule(combined, admin, 'invalid', [past], revision);
    combined.update(ref(admin, 'invalid'), { reservedSeatCount: 1, updatedAt: serverTimestamp() });
    await assertFails(combined.commit());
    for (const part of stages) await assertFails(schedule(admin, 'invalid', [past], revision, {}, part));
    await assertFails(updateDoc(ref(admin, 'invalid'), patch([past], revision)));
    const missingParentWrite = writeBatch(admin);
    missingParentWrite.set(doc(admin, 'activities', 'invalid', 'scheduleChecks', 'first'), {
      updatedAt: serverTimestamp(), ids: ['legacy'],
    });
    await assertFails(missingParentWrite.commit());
    await assertFails(getDocFromServer(doc(admin, 'activities', 'max', 'scheduleChecks', 'first')));
    assert.equal((await snapshot(admin, 'invalid')).get('timeSlots'), undefined);
  });

  await suite.test('competing transactions accept one exact revision and reject a stale write', async () => {
    const edit = (db, terms) => runTransaction(db, async tx => {
      const current = await tx.get(ref(db, 'race'));
      if (!current.get('updatedAt').isEqual(revision)) throw Error('STALE_ACTIVITY');
      stageSchedule(tx, db, 'race', terms, revision);
    });
    const results = await Promise.allSettled([edit(admin, [legacy, future]), edit(professor, [past, legacy])]);
    assert.equal(results.filter(result => result.status === 'fulfilled').length, 1);
    await assertFails(schedule(admin, 'race', [past], revision));
    const winner = (await snapshot(admin, 'race')).get('timeSlots');
    assert.ok(winner.length === 2);
  });

  await suite.test('first and final bounds govern enrollment and completion and preserve every historical record', async () => {
    await assertSucceeds(schedule(admin, 'gates', [past, future]));
    await assertFails(enroll(highschool, 'gates', 'highschool'));
    const complete = () => updateDoc(row(student, 'gates', participant), {
      status: 'COMPLETED', completedFromUpdatedAt: revision, updatedAt: serverTimestamp(),
    });
    await assertFails(complete());
    const current = await snapshot(admin, 'gates');
    await assertSucceeds(schedule(professor, 'gates', [past], current.get('updatedAt')));
    await assertSucceeds(complete());
    assert.equal((await snapshot(admin, 'gates')).get('reservedSeatCount'), 2);
    for (const [uid, status] of [[participant, 'COMPLETED'], ['historical', 'COMPLETED'], ['cancelled-participant', 'CANCELLED']]) {
      const found = await getDocFromServer(row(professor, 'gates', uid));
      assert.equal(found.get('status'), status);
      assert.ok(found.get('createdAt').isEqual(audit.createdAt));
    }
  });

  await suite.test('an intervening enrollment invalidates an open schedule revision', async () => {
    const read = Promise.withResolvers();
    const resume = Promise.withResolvers();
    let paused = false;
    const edit = runTransaction(professor, async tx => {
      const current = await tx.get(ref(professor, 'enroll-race'));
      if (!current.get('updatedAt').isEqual(revision)) throw Error('STALE_ACTIVITY');
      if (!paused) {
        paused = true;
        read.resolve();
        await resume.promise;
      }
      stageSchedule(tx, professor, 'enroll-race', [past], revision);
    });
    const rejected = assert.rejects(edit, /STALE_ACTIVITY|permission-denied/i);
    await read.promise;
    await assertSucceeds(enroll(student, 'enroll-race'));
    resume.resolve();
    await rejected;
    const current = await snapshot(admin, 'enroll-race');
    assert.equal(current.get('reservedSeatCount'), 1);
    await assertSucceeds(schedule(admin, 'enroll-race', [past], current.get('updatedAt')));
    assert.equal((await snapshot(admin, 'enroll-race')).get('reservedSeatCount'), 1);
  });

  await suite.test('a signup pending before a schedule change cannot use the old cutoff', async () => {
    const read = Promise.withResolvers();
    const resume = Promise.withResolvers();
    let paused = false;
    const signup = runTransaction(student, async tx => {
      const activity = await tx.get(ref(student, 'cutoff-race'));
      if (activity.get('startsAt').toMillis() <= Date.now()) throw Error('CLOSED');
      if (!paused) {
        paused = true;
        read.resolve();
        await resume.promise;
      }
      tx.set(row(student, 'cutoff-race', participant), {
        activityId: 'cutoff-race', studentId: participant, status: 'ACTIVE',
        createdAt: serverTimestamp(), updatedAt: serverTimestamp(), participantDisplayName: participant,
      });
      tx.update(activity.ref, { reservedSeatCount: increment(1), updatedAt: serverTimestamp() });
    });
    const rejected = assert.rejects(signup, /CLOSED|permission-denied/i);
    await read.promise;
    await assertSucceeds(schedule(admin, 'cutoff-race', [past]));
    resume.resolve();
    await rejected;
    assert.equal((await snapshot(admin, 'cutoff-race')).get('reservedSeatCount'), 0);
    assert.equal((await getDocFromServer(row(student, 'cutoff-race', participant))).exists(), false);
  });
});
