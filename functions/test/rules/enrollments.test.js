import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import {
  collection, deleteDoc, doc, documentId, getDocFromServer, getDocsFromServer, limit, orderBy, query,
  serverTimestamp, setDoc, startAfter, Timestamp, updateDoc, where, writeBatch,
} from 'firebase/firestore';
import { fixtures } from '../../scripts/emulator-fixtures.js';
import { pairId } from '../../src/pairId.js';

const projectId = 'demo-asta-sad-spark01';
const student = 'fb05-student-01';
const highschool = 'fb05-highschool-01';
const admin = 'fb05-admin-01';
const professor = 'fb05-professor-01';
const sameRevision = new Timestamp(1796688000, 123456000);
const seeded = fixtures();
const audit = { createdAt: sameRevision, updatedAt: sameRevision };
const owner = (uid) => where('studentId', '==', uid);
const docs = (db) => collection(db, 'enrollments');
const enrollment = (db, id) => doc(db, 'enrollments', id);
const getPage = (db, uid, ...tail) => getDocsFromServer(query(
  docs(db), owner(uid), orderBy('updatedAt', 'desc'), orderBy(documentId(), 'desc'), ...tail, limit(26),
));
const seededRow = (uid) => seeded.content.find(({ path, fields }) =>
  path.startsWith('enrollments/') && fields.studentId === uid);
const fromSeed = (fields) => Object.fromEntries(Object.entries(fields).map(([key, value]) =>
  [key, value?.constructor?.name === 'Timestamp' ? new Timestamp(value.seconds, value.nanoseconds) : value]));

test('SPARK-01 own enrollment reads through Firestore Security Rules', async (suite) => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId);
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
  const rulesFile = process.env.SPARK_CLOUD_ENROLLMENT_RULES === '1'
    ? '../../../firebase/spark-enrollment/firestore.rules' : '../../../firestore.rules';
  const rules = await readFile(new URL(rulesFile, import.meta.url), 'utf8');
  const env = await initializeTestEnvironment({ projectId, firestore: { host: '127.0.0.1', port: 8080, rules } });
  suite.after(() => env.cleanup());

  const client = (uid, claims) => env.authenticatedContext(uid, claims).firestore();
  const first = seededRow(student);
  const second = seededRow(highschool);
  const id = first.path.split('/')[1];
  const rows = new Map();
  await env.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    const batch = writeBatch(db);
    for (const { path, fields } of [...seeded.catalog, ...seeded.content]) {
      batch.set(doc(db, path), fromSeed(fields));
      if (path.startsWith('enrollments/') && fields.studentId === student) {
        rows.set(path.split('/')[1], fromSeed(fields));
      }
    }
    for (const uid of [student, highschool, admin, professor, 'banned', 'inactive']) {
      const fixture = seeded.users.find((item) => item.uid === uid);
      const data = { role: 'STUDENT', status: 'ACTIVE', displayName: uid, email: `${uid}@example.invalid`, ...audit };
      if (fixture?.schoolId) data.schoolId = fixture.schoolId;
      if (fixture) data.role = fixture.role;
      if (uid === 'banned') data.status = 'BANNED';
      if (uid === 'inactive') data.status = 'INACTIVE';
      batch.set(doc(db, 'users', uid), data);
    }
    for (const uid of [admin, professor, 'banned', 'inactive', 'missing']) {
      batch.set(enrollment(db, pairId('denied-own', uid)), {
        activityId: 'denied-own', studentId: uid, status: 'ACTIVE', ...audit,
      });
    }
    for (let i = 0; i < 30; i++) {
      const activityId = `qa-page-${i}`;
      const row = { activityId, studentId: student, status: 'CANCELLED', cancellationReason: 'QA', ...audit };
      const rowId = pairId(activityId, student);
      rows.set(rowId, row);
      batch.set(enrollment(db, rowId), row);
    }
    // A deliberately inconsistent ID lets the test distinguish field ownership from path assumptions.
    batch.set(enrollment(db, pairId('mismatched-owner', student)), {
      activityId: 'mismatched-owner', studentId: highschool, status: 'ACTIVE', ...audit,
    });
    await batch.commit();
  });

  await suite.test('active eligible accounts can read their own seeded record and see an empty missing lookup', async () => {
    for (const [uid, row] of [[student, first], [highschool, second]]) {
      const db = client(uid);
      const own = await assertSucceeds(getDocFromServer(doc(db, row.path)));
      assert.equal(own.get('studentId'), uid);
      assert.equal(own.get('status'), row.fields.status);
      assert.equal(own.get('updatedAt').nanoseconds, row.fields.updatedAt.nanoseconds);
      assert.equal((await assertSucceeds(getDocFromServer(enrollment(db, pairId('missing', uid))))).exists(), false);
      await assertFails(getDocFromServer(doc(db, uid === student ? second.path : first.path)));
    }
    const db = client(student);
    const mismatched = pairId('mismatched-owner', student);
    await assertFails(getDocFromServer(enrollment(db, mismatched)));
  });

  await suite.test('pagination returns only the caller’s documents and ties use descending document ID', async () => {
    const db = client(student);
    const expected = [...rows].sort(([aId, a], [bId, b]) =>
      b.updatedAt.seconds - a.updatedAt.seconds || b.updatedAt.nanoseconds - a.updatedAt.nanoseconds ||
      (aId < bId ? 1 : aId > bId ? -1 : 0)).map(([rowId]) => rowId);
    const page = await assertSucceeds(getPage(db, student));
    assert.equal(page.size, 26);
    const consumed = page.docs.slice(0, 25);
    const last = consumed.at(-1);
    const next = await assertSucceeds(getPage(db, student, startAfter(last.get('updatedAt'), last.id)));
    assert.deepEqual([...consumed, ...next.docs].map((snapshot) => snapshot.id), expected);
    await assertFails(getDocsFromServer(query(docs(db), limit(26))));
    await assertFails(getDocsFromServer(query(docs(db), owner(student))));
    await assertFails(getDocsFromServer(query(docs(db), owner(student), limit(27))));
    await assertFails(getPage(db, highschool));
    await assertFails(getDocsFromServer(query(docs(db), where('studentId', 'in', [student, highschool]), limit(26))));
  });

  await suite.test('signed-out, missing, banned, inactive, admin and professor profiles cannot read', async () => {
    for (const uid of ['missing', 'banned', 'inactive', admin, professor]) {
      const db = client(uid, { role: 'STUDENT' });
      await assertFails(getDocFromServer(enrollment(db, pairId('denied-own', uid))));
      await assertFails(getPage(db, uid));
    }
    const anonymous = env.unauthenticatedContext().firestore();
    await assertFails(getDocFromServer(enrollment(anonymous, id)));
    await assertFails(getPage(anonymous, student));
    const db = client(student);
    await env.withSecurityRulesDisabled((context) => updateDoc(doc(context.firestore(), 'users', student), { status: 'BANNED' }));
    try {
      await assertFails(getDocFromServer(enrollment(db, id)));
      await assertFails(getPage(db, student));
    } finally {
      await env.withSecurityRulesDisabled((context) => updateDoc(doc(context.firestore(), 'users', student), { status: 'ACTIVE' }));
    }
  });

  await suite.test('all roles remain unable to write enrollments or tamper with activity counters', async () => {
    for (const uid of [student, highschool, admin, professor]) {
      const db = client(uid);
      await assertFails(setDoc(enrollment(db, pairId('fb05-activity-04', uid)), {
        activityId: 'fb05-activity-04', studentId: uid, status: 'ACTIVE',
        createdAt: serverTimestamp(), updatedAt: serverTimestamp(),
      }));
      await assertFails(updateDoc(enrollment(db, id), { status: 'CANCELLED', updatedAt: serverTimestamp() }));
      await assertFails(deleteDoc(enrollment(db, id)));
      await assertFails(updateDoc(doc(db, 'activities', 'fb05-activity-04'),
        { reservedSeatCount: 0, updatedAt: serverTimestamp() }));
    }
  });
});
