import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import {
  collection, doc, documentId, getDocFromServer, getDocsFromServer, limit, orderBy, query,
  serverTimestamp, startAfter, Timestamp, where, writeBatch,
} from 'firebase/firestore';
import { pairId } from '../../src/pairId.js';

const projectId = 'demo-asta-sad-spark05';
const cloud = process.env.SPARK_CLOUD_ENROLLMENT_RULES === '1';
const issued = new Timestamp(Math.floor(Date.now() / 1000) - 3600, 123456000);
const student = 'student';
const highschool = 'highschool';
const audit = { createdAt: issued, updatedAt: issued };
const ref = (db, activityId, uid) => doc(db, 'enrollments', pairId(activityId, uid));
const roster = (db, activityId, after) => query(collection(db, 'enrollments'),
  where('activityId', '==', activityId), orderBy('updatedAt', 'desc'), orderBy(documentId(), 'desc'),
  ...(after ? [startAfter(after.get('updatedAt'), after.id)] : []), limit(26));
const find = (db, activityId, uid) => query(collection(db, 'enrollments'),
  where('activityId', '==', activityId), where('studentId', '==', uid), limit(2));

test('SPARK-05 scoped roster Rules', { timeout: 120_000 }, async (suite) => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId);
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
  const source = cloud ? '../../../firebase/spark-enrollment/firestore.rules' : '../../../firestore.rules';
  const rules = await readFile(new URL(source, import.meta.url), 'utf8');
  const env = await initializeTestEnvironment({ projectId, firestore: { host: '127.0.0.1', port: 8080, rules } });
  suite.after(() => env.cleanup());
  const client = (uid) => env.authenticatedContext(uid, { role: 'ADMIN' }).firestore();
  const expected = [];
  await env.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    const batch = writeBatch(db);
    for (const school of ['first-school', 'other-school']) batch.set(doc(db, 'schools', school), { name: school });
    for (const [uid, role, status, schoolId] of [
      ['admin', 'ADMIN', 'ACTIVE'], ['prof', 'PROFESSOR', 'ACTIVE', 'first-school'],
      ['other-prof', 'PROFESSOR', 'ACTIVE', 'other-school'], ['banned', 'PROFESSOR', 'BANNED', 'first-school'],
      ['inactive', 'ADMIN', 'INACTIVE'], ['orphan-prof', 'PROFESSOR', 'ACTIVE', 'missing-school'],
      [student, 'STUDENT', 'ACTIVE'], [highschool, 'HIGHSCHOOL_STUDENT', 'ACTIVE'],
    ]) {
      batch.set(doc(db, 'users', uid), {
        displayName: uid, email: uid + '@example.invalid', phone: 'privatan telefon', role, status,
        ...audit, ...(schoolId ? { schoolId } : {}),
      });
    }

    for (const [id, schoolId, status] of [
      ['first', 'first-school', 'REMOVED'], ['empty', 'first-school', 'PUBLISHED'],
      ['other', 'other-school', 'CANCELLED'], ['other-empty', 'other-school', 'PUBLISHED'],
    ]) batch.set(doc(db, 'activities', id), { schoolId, status });
    for (let i = 0; i < 33; i++) {
      const uid = [student, highschool][i] ?? 'historical-' + i;
      const enrollment = ref(db, 'first', uid);
      const status = ['ACTIVE', 'CANCELLED', 'COMPLETED'][i % 3];
      const updatedAt = new Timestamp(issued.seconds, issued.nanoseconds + (i % 4) * 1000);
      expected.push({ id: enrollment.id, updatedAt });
      batch.set(enrollment, {
        activityId: 'first', studentId: uid, status, ...audit, updatedAt,
        ...(i === 0 ? { participantDisplayName: 'Ime učesnika' } : {}),
        ...(i === 1 ? { cancellationReason: 'Istorijska beleška' } : {}),
      });
    }
    batch.set(ref(db, 'other', student), { activityId: 'other', studentId: student, status: 'COMPLETED', ...audit });
    await batch.commit();
  });

  await suite.test('admin reads both schools and professors only the school on the activity', async () => {
    const admin = client('admin');
    assert.equal((await assertSucceeds(getDocsFromServer(roster(admin, 'first')))).size, 26);
    assert.equal((await assertSucceeds(getDocsFromServer(roster(admin, 'other')))).size, 1);
    const professor = client('prof');
    assert.equal((await assertSucceeds(getDocsFromServer(roster(professor, 'first')))).size, 26);
    assert.equal((await assertSucceeds(getDocsFromServer(roster(professor, 'empty')))).size, 0);
    await assertFails(getDocsFromServer(roster(professor, 'other')));
    await assertFails(getDocsFromServer(roster(professor, 'other-empty')));
    await assertFails(getDocsFromServer(roster(admin, 'missing')));
    await assertFails(getDocFromServer(ref(professor, 'other', student)));
    await assertSucceeds(getDocFromServer(ref(professor, 'first', student)));
    await assertFails(getDocsFromServer(find(professor, 'other', student)));
    assert.equal((await assertSucceeds(getDocsFromServer(find(professor, 'first', student)))).size, 1);
    assert.equal((await assertSucceeds(getDocsFromServer(find(professor, 'first', 'absent')))).size, 0);
    await assertSucceeds(getDocsFromServer(roster(client('other-prof'), 'other')));
    if (cloud) {
      await assertSucceeds(getDocFromServer(doc(professor, 'activities', 'first')));
      await assertFails(getDocFromServer(doc(professor, 'activities', 'other')));
    }
    assert.equal((await assertSucceeds(getDocFromServer(doc(admin, 'users', student)))).id, student);
  });

  await suite.test('pages have exact revisions and stable order across every status', async () => {
    const db = client('prof');
    const firstPage = await getDocsFromServer(roster(db, 'first'));
    const consumed = firstPage.docs.slice(0, 25);
    const rest = await getDocsFromServer(roster(db, 'first', consumed.at(-1)));
    const items = [...consumed, ...rest.docs];
    expected.sort((a, b) => b.updatedAt.nanoseconds - a.updatedAt.nanoseconds ||
      (a.id < b.id ? 1 : a.id > b.id ? -1 : 0));
    assert.deepEqual(items.map((item) => item.id), expected.map((item) => item.id));
    assert.deepEqual(items.map((item) => item.get('updatedAt').nanoseconds), expected.map((item) => item.updatedAt.nanoseconds));
    assert.deepEqual(new Set(items.map((item) => item.get('status'))), new Set(['ACTIVE', 'CANCELLED', 'COMPLETED']));
    const named = items.find((item) => item.get('studentId') === student);
    assert.equal(named.get('participantDisplayName'), 'Ime učesnika');
    assert.equal(named.get('email'), undefined);
    assert.equal(named.get('phone'), undefined);
    assert.equal(items.find((item) => item.get('studentId') === highschool).get('cancellationReason'), 'Istorijska beleška');
  });

  await suite.test('restricted callers and unbounded queries cannot enumerate rosters', async () => {
    for (const db of [student, highschool, 'banned', 'inactive', 'orphan-prof', 'missing'].map(client)
      .concat(env.unauthenticatedContext().firestore())) {
      await assertFails(getDocsFromServer(roster(db, 'first')));
    }
    for (const db of [client('admin'), client('prof')]) {
      await assertFails(getDocsFromServer(query(collection(db, 'enrollments'), limit(26))));
      await assertFails(getDocsFromServer(query(collection(db, 'enrollments'), where('activityId', '==', 'first'))));
      await assertFails(getDocsFromServer(query(collection(db, 'enrollments'), where('activityId', '==', 'first'), limit(27))));
    }
    const professor = client('prof');
    await assertFails(getDocsFromServer(query(collection(professor, 'enrollments'),
      where('activityId', 'in', ['first', 'other']), limit(26))));
    await assertFails(getDocsFromServer(query(collection(professor, 'enrollments'),
      where('studentId', '==', student), limit(26))));
  });

  await suite.test('owners keep own reads, managers gain no private profile or enrollment write access', async () => {
    const owner = client(student);
    await assertSucceeds(getDocFromServer(ref(owner, 'first', student)));
    await assertFails(getDocFromServer(ref(owner, 'first', highschool)));
    const own = await assertSucceeds(getDocsFromServer(query(collection(owner, 'enrollments'),
      where('studentId', '==', student), orderBy('updatedAt', 'desc'), limit(26))));
    assert.equal(own.size, 2);
    for (const db of [owner, client('prof')]) {
      await assertFails(getDocFromServer(doc(db, 'users', highschool)));
      await assertFails(getDocsFromServer(query(collection(db, 'users'), limit(1))));
    }
    for (const uid of ['admin', 'prof', student]) {
      const db = client(uid);
      await assertFails(writeBatch(db).update(ref(db, 'first', student), {
        participantDisplayName: 'Impersonation', updatedAt: serverTimestamp(),
      }).commit());
    }
  });

  await suite.test('exact-email filters do not grant a professor or participant a profile lookup', async () => {
    for (const uid of ['prof', student, highschool, 'banned', 'missing']) {
      const db = client(uid);
      for (const email of [student + '@example.invalid', 'absent@example.invalid']) {
        await assertFails(getDocsFromServer(query(collection(db, 'users'), where('email', '==', email), limit(1))));
      }
    }
    const db = client('admin');
    const matches = await assertSucceeds(getDocsFromServer(query(collection(db, 'users'),
      where('email', '==', student + '@example.invalid'), limit(1))));
    assert.deepEqual(matches.docs.map((item) => item.id), [student]);
  });
});
