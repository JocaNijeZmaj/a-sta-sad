import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import { deleteDoc, deleteField, doc, getDocFromServer, increment, runTransaction, serverTimestamp, setDoc, Timestamp, updateDoc, writeBatch } from 'firebase/firestore';
import { pairId } from '../../src/pairId.js';

const projectId = 'demo-asta-sad-spark10';
const scoped = process.env.SPARK_CLOUD_ENROLLMENT_RULES === '1';
const old = Timestamp.fromMillis(Date.now() - 3600000);
const future = Timestamp.fromMillis(Date.now() + 3600000);
const end = Timestamp.fromMillis(Date.now() + 7200000);
const audit = { createdAt: old, updatedAt: old };
const school = { name: 'Škola', city: 'Grad', description: 'Opis škole', ...audit };
const program = (schoolId) => ({ schoolId, title: 'Smer', description: 'Opis smera', ...audit });
const activity = (schoolId, authorId = 'professor') => ({
  schoolId, authorId, title: 'Dan škole', description: 'Opis', location: 'Sala', type: 'FAIR',
  startsAt: future, endsAt: end, capacity: 4, reservedSeatCount: 0, status: 'PUBLISHED', cost: 0, ...audit,
});
const question = (schoolId) => ({
  schoolId, authorId: 'pupil', title: 'Šta se uči?', body: 'Pitanje', tags: [],
  status: 'PUBLISHED', publishedAnswerCount: 0, ...audit,
});
const updated = () => ({ createdAt: serverTimestamp(), updatedAt: serverTimestamp() });
const patch = (revision = old) => ({
  archivedAt: serverTimestamp(), archivedFromUpdatedAt: revision, updatedAt: serverTimestamp(),
});
const entry = (db, group, id) => doc(db, group, id);
const archive = (db, group, id, revision) => updateDoc(entry(db, group, id), patch(revision));

test('the scoped catalog uses the existing program list index', async () => {
  const readIndexes = async path => JSON.parse(await readFile(new URL(path, import.meta.url), 'utf8')).indexes;
  const local = await readIndexes('../../../firestore.indexes.json');
  const cloud = await readIndexes('../../../firebase/spark-enrollment/firestore.indexes.json');
  const expected = [{
    collectionGroup: 'programs', queryScope: 'COLLECTION', fields: [
      { fieldPath: 'schoolId', order: 'ASCENDING' }, { fieldPath: 'title', order: 'ASCENDING' },
    ],
  }];
  for (const indexes of [local, cloud]) {
    assert.deepEqual(indexes.filter(index => index.collectionGroup === 'programs'), expected);
  }
});

test('terminal catalog archive on the Firestore emulator', { timeout: 120_000 }, async (suite) => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId);
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
  const file = scoped ? '../../../firebase/spark-enrollment/firestore.rules' : '../../../firestore.rules';
  const rules = await readFile(new URL(file, import.meta.url), 'utf8');
  const env = await initializeTestEnvironment({ projectId, firestore: { host: '127.0.0.1', port: 8080, rules } });
  suite.after(() => env.cleanup());
  const client = (uid) => env.authenticatedContext(uid, { role: 'ADMIN' }).firestore();
  const admin = client('admin');
  const professor = client('professor');
  const other = client('other');
  const student = client('student');
  const pupil = client('pupil');
  const anonymous = env.unauthenticatedContext().firestore();
  const read = async (db, group, id) => (await getDocFromServer(entry(db, group, id))).data();
  const writeQuestion = (id, schoolId) => setDoc(entry(pupil, 'questions', id), { ...question(schoolId), ...updated() });

  await env.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    const batch = writeBatch(db);
    for (const id of ['own', 'other-school', 'open', 'race', 'duplicate', 'same-batch', 'removed-parent', 'concurrent-parent']) {
      batch.set(entry(db, 'schools', id), school);
    }
    batch.set(entry(db, 'programs', 'own-program'), program('own'));
    for (const [uid, role, extras = {}] of [
      ['admin', 'ADMIN'], ['professor', 'PROFESSOR', { schoolId: 'own' }],
      ['other', 'PROFESSOR', { schoolId: 'other-school' }], ['student', 'STUDENT', { programId: 'own-program' }],
      ['pupil', 'HIGHSCHOOL_STUDENT'], ['banned', 'ADMIN', { status: 'BANNED' }],
      ['inactive', 'ADMIN', { status: 'INACTIVE' }],
    ]) batch.set(entry(db, 'users', uid), { displayName: uid, email: uid+'@example.invalid', role, status: 'ACTIVE', ...audit, ...extras });
    for (const [id, parent, status, count] of [
      ['history', 'own', 'PUBLISHED', 1], ['removed', 'removed-parent', 'REMOVED', 1],
      ['scheduled', 'own', 'PUBLISHED', 0], ['concurrent', 'concurrent-parent', 'PUBLISHED', 0],
      ['concurrent-schedule', 'concurrent-parent', 'PUBLISHED', 0], ['concurrent-roster', 'concurrent-parent', 'PUBLISHED', 1],
    ]) batch.set(entry(db, 'activities', id), { ...activity(parent), status, reservedSeatCount: count });
    for (const [id, status] of [['history', 'COMPLETED'], ['removed', 'ACTIVE'], ['concurrent-roster', 'ACTIVE']]) {
      batch.set(entry(db, 'enrollments', pairId(id, 'student')), { activityId: id, studentId: 'student', status, ...audit });
    }
    batch.set(entry(db, 'questions', 'historical'), { ...question('own'), publishedAnswerCount: 1 });
    batch.set(entry(db, 'answers', 'historical'), {
      questionId: 'historical', authorId: 'professor', body: 'Odgovor', status: 'PUBLISHED', upvoteCount: 0, ...audit,
    });
    await batch.commit();
  });

  await suite.test('only active admins may archive, and hard deletion is denied', async () => {
    for (const db of [professor, other, student, pupil, client('banned'), client('inactive'), client('missing'), anonymous]) {
      await assertFails(archive(db, 'schools', 'own'));
      await assertFails(archive(db, 'programs', 'own-program'));
    }
    for (const [group, id] of [['schools', 'open'], ['schools', 'own'], ['programs', 'own-program'], ['activities', 'history']]) {
      await assertFails(deleteDoc(entry(admin, group, id)));
    }
    await assertFails(getDocFromServer(entry(anonymous, 'schools', 'own')));
  });

  await suite.test('archiving a referenced school and program retains identity, historical enrollments and forum data', async () => {
    await assertSucceeds(archive(admin, 'schools', 'own'));
    await assertSucceeds(archive(admin, 'programs', 'own-program'));
    for (const [group, id] of [['schools', 'own'], ['programs', 'own-program']]) {
      const row = await read(student, group, id);
      assert.ok(row.createdAt.isEqual(old));
      assert.ok(row.archivedFromUpdatedAt.isEqual(old));
      assert.ok(row.archivedAt.isEqual(row.updatedAt));
    }
    assert.equal((await read(student, 'programs', 'own-program')).schoolId, 'own');
    assert.equal((await read(student, 'enrollments', pairId('history','student'))).status, 'COMPLETED');
    assert.equal((await read(professor, 'activities', 'history')).schoolId, 'own');
    assert.equal((await read(student, 'questions', 'historical')).schoolId, 'own');
    assert.equal((await read(pupil, 'answers', 'historical')).questionId, 'historical');
    await assertFails(writeQuestion('new-after', 'own'));
    await assertFails(setDoc(entry(admin, 'programs', 'new-after'), { ...program('own'), ...updated() }));
    await assertFails(setDoc(entry(professor, 'activities', 'new-after'), { ...activity('own'), ...updated() }));
    await assertFails(updateDoc(entry(admin, 'schools', 'own'), { name: 'Promena', updatedAt: serverTimestamp() }));
    await assertFails(updateDoc(entry(admin, 'programs', 'own-program'), { title: 'Promena', updatedAt: serverTimestamp() }));
  });

  await suite.test('archive is guarded by the exact revision and rejects forged metadata and excess edits', async () => {
    const ref = entry(admin, 'schools', 'open');
    for (const fields of [
      { name: 'Forged' }, { archivedAt: future }, { updatedAt: old }, { createdAt: future },
      { archivedFromUpdatedAt: Timestamp.fromMillis(old.toMillis() - 1) }, { archivedFromUpdatedAt: deleteField() },
    ]) await assertFails(updateDoc(ref, { ...patch(), ...fields }));
    const programRef = entry(admin, 'programs', 'own-program');
    await assertFails(updateDoc(programRef, { ...patch(), schoolId: 'other-school' }));
    await assertFails(updateDoc(programRef, { archivedAt: deleteField(), archivedFromUpdatedAt: deleteField(), updatedAt: serverTimestamp() }));
    await assertFails(setDoc(entry(admin,'schools','forged-create'), { ...school, ...updated(), ...patch() }));
  });

  await suite.test('duplicate archive requests leave one immutable receipt', async () => {
    const ref = entry(admin, 'schools', 'duplicate');
    const transaction = () => runTransaction(admin, async tx => {
      const snapshot = await tx.get(ref);
      if (snapshot.get('archivedAt')) return 'already-archived';
      tx.update(ref, patch(old));
      return 'archived';
    });
    const results = await Promise.allSettled([transaction(), transaction()]);
    assert.equal(results.filter(result => result.value === 'archived').length, 1);
    const saved = await read(admin, 'schools', 'duplicate');
    await assertFails(archive(admin, 'schools', 'duplicate', saved.updatedAt));
    assert.deepEqual(await read(admin, 'schools', 'duplicate'), saved);
  });

  await suite.test('concurrent creation can only precede archival and a same-batch reference fails', async () => {
    const results = await Promise.allSettled([writeQuestion('racing', 'race'), archive(admin, 'schools', 'race')]);
    assert.equal(results[1].status, 'fulfilled');
    if (results[0].status === 'fulfilled') assert.equal((await read(pupil, 'questions', 'racing')).schoolId, 'race');
    await assertFails(writeQuestion('too-late', 'race'));
    const batch = writeBatch(admin);
    batch.update(entry(admin, 'schools', 'same-batch'), patch());
    batch.set(entry(admin, 'programs', 'same-batch-child'), { ...program('same-batch'), ...updated() });
    await assertFails(batch.commit());
    assert.equal((await read(admin, 'schools', 'same-batch')).archivedAt, undefined);
  });

  await suite.test('existing activities retain schedule and participation while their school is archived', async () => {
    const archived = await read(admin, 'schools', 'own');
    const scheduled = entry(professor, 'activities', 'scheduled');
    const batch = writeBatch(professor);
    batch.update(scheduled, {
      startsAt: future, endsAt: end, timeSlots: [{ id: 'term', startsAt: future, endsAt: end }],
      schedulePreviousUpdatedAt: old, updatedAt: serverTimestamp(),
    });
    for (const part of ['first','middle','last']) {
      batch.set(doc(scheduled, 'scheduleChecks', part), {
        updatedAt: serverTimestamp(), ...(part === 'first' ? { ids: ['term'] } : {}),
      });
    }
    await assertSucceeds(batch.commit());
    const signup = writeBatch(student);
    signup.set(entry(student, 'enrollments', pairId('scheduled', 'student')), {
      activityId: 'scheduled', studentId: 'student', status: 'ACTIVE', participantDisplayName: 'student', ...updated(),
    });
    signup.update(entry(student,'activities','scheduled'), { reservedSeatCount: increment(1), updatedAt: serverTimestamp() });
    await assertSucceeds(signup.commit());
    assert.deepEqual(await read(admin, 'schools', 'own'), archived);
    assert.equal((await read(professor, 'activities', 'scheduled')).reservedSeatCount, 1);
    await assertFails(getDocFromServer(entry(student, 'activities', 'removed')));
    await assertSucceeds(archive(admin, 'schools', 'removed-parent'));
    const own = entry(student, 'enrollments', pairId('removed','student'));
    const cancel = writeBatch(student);
    cancel.update(own, {
      status: 'CANCELLED', cancelledFromUpdatedAt: old, cancellationReason: 'Promena plana', updatedAt: serverTimestamp(),
    });
    cancel.update(entry(student,'activities','removed'), { reservedSeatCount: increment(-1), updatedAt: serverTimestamp() });
    await assertSucceeds(cancel.commit());
    assert.equal((await getDocFromServer(own)).get('status'), 'CANCELLED');
    assert.equal((await read(admin, 'activities', 'removed')).reservedSeatCount, 0);
  });
  await suite.test('school archival can commit concurrently with scheduling, enrollment and manager removal', async () => {
    const event = entry(admin, 'activities', 'concurrent-schedule');
    const schedule = writeBatch(admin);
    schedule.update(event, {
      timeSlots: [{ id: 'legacy', startsAt: future, endsAt: end }],
      schedulePreviousUpdatedAt: old, updatedAt: serverTimestamp(),
    });
    for (const part of ['first', 'middle', 'last']) {
      schedule.set(doc(event, 'scheduleChecks', part), {
        updatedAt: serverTimestamp(), ...(part === 'first' ? { ids: ['legacy'] } : {}),
      });
    }
    const signup = writeBatch(student);
    const signupId = pairId('concurrent', 'student');
    signup.set(entry(student, 'enrollments', signupId), {
      activityId: 'concurrent', studentId: 'student', status: 'ACTIVE', participantDisplayName: 'student', ...updated(),
    });
    signup.update(entry(student, 'activities', 'concurrent'), { reservedSeatCount: increment(1), updatedAt: serverTimestamp() });
    const remove = writeBatch(admin);
    const removalId = pairId('concurrent-roster', 'student');
    remove.update(entry(admin, 'enrollments', removalId), {
      status: 'CANCELLED', cancelledFromUpdatedAt: old, updatedAt: serverTimestamp(),
      cancellationReason: 'Prijavu je otkazao organizator aktivnosti.',
    });
    remove.update(entry(admin, 'activities', 'concurrent-roster'), { reservedSeatCount: increment(-1), updatedAt: serverTimestamp() });
    remove.set(entry(admin, '_rosterRemovals', 'concurrent-roster'), { enrollmentId: removalId, updatedAt: serverTimestamp() });
    await Promise.all([
      assertSucceeds(archive(admin, 'schools', 'concurrent-parent')),
      assertSucceeds(schedule.commit()), assertSucceeds(signup.commit()), assertSucceeds(remove.commit()),
    ]);
    assert.equal((await read(admin, 'activities', 'concurrent-schedule')).timeSlots.length, 1);
    assert.equal((await read(student, 'enrollments', signupId)).status, 'ACTIVE');
    assert.equal((await read(student, 'enrollments', removalId)).status, 'CANCELLED');
    assert.equal((await read(admin, 'activities', 'concurrent-roster')).reservedSeatCount, 0);
  });

});
