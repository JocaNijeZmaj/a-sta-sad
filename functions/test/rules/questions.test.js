import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import {
  collection, deleteDoc, doc, documentId, getDocFromServer, getDocsFromServer, limit, orderBy,
  query, serverTimestamp, setDoc, startAfter, Timestamp, updateDoc, where, writeBatch,
} from 'firebase/firestore';

const projectId = 'demo-asta-sad-forum';
const now = Timestamp.fromMillis(Date.UTC(2026, 11, 2));
const audit = { createdAt: now, updatedAt: now };
const authorId = 'highschool';
const schoolId = 'school';
const published = where('status', '==', 'PUBLISHED');
const question = (extra = {}) => ({
  authorId, title: 'Kako izgleda radionica?', body: 'Da li je potrebno iskustvo?',
  tags: ['radionice', 'stručni kurs'], status: 'PUBLISHED', publishedAnswerCount: 0, ...audit, ...extra,
});

test('question-only forum rules in an isolated project', async (suite) => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId);
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
  const rules = await readFile(new URL('../../../firestore.rules', import.meta.url), 'utf8');
  const env = await initializeTestEnvironment({ projectId, firestore: { host: '127.0.0.1', port: 8080, rules } });
  suite.after(() => env.cleanup());
  const client = (uid, claims) => env.authenticatedContext(uid, claims).firestore();
  const admin = client('admin');
  const professor = client('professor');
  const student = client('student');
  const highschool = client(authorId);
  const absent = client('unknown');
  const banned = client('banned');
  const malformed = client('invalid');
  const anonymous = env.unauthenticatedContext().firestore();
  const ref = (db, id) => doc(db, 'questions', id);
  const list = (db, ...filters) => getDocsFromServer(query(collection(db, 'questions'), ...filters,
    orderBy('createdAt', 'desc'), orderBy(documentId(), 'desc'), limit(2)));
  const create = (db, id, fields = {}) => setDoc(ref(db, id), question({
    createdAt: serverTimestamp(), updatedAt: serverTimestamp(), ...fields,
  }));
  const ids = (results) => results.docs.map((snapshot) => snapshot.id);

  await env.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    const batch = writeBatch(db);
    batch.set(doc(db, 'schools', schoolId), { name: 'Test škola', city: 'Test grad', description: 'Opis', ...audit });
    for (const [uid, role, extra = {}] of [
      ['admin', 'ADMIN'], ['professor', 'PROFESSOR', { schoolId }], ['student', 'STUDENT'],
      [authorId, 'HIGHSCHOOL_STUDENT'], ['banned', 'HIGHSCHOOL_STUDENT', { status: 'BANNED' }],
      ['invalid', 'UNRECOGNIZED'],
    ]) {
      batch.set(doc(db, 'users', uid), {
        role, displayName: uid, status: 'ACTIVE', email: `${uid}@example.invalid`, ...audit, ...extra,
      });
    }
    for (const [id, fields] of [
      ['a', { schoolId }], ['b', { tags: ['upis'] }], ['c', { schoolId, publishedAnswerCount: 2, acceptedAnswerId: 'answer' }],
      ['hidden', { schoolId, status: 'HIDDEN' }],
    ]) batch.set(ref(db, id), question(fields));
    batch.set(doc(db, 'answers', 'answer'), { questionId: 'c', authorId: 'student' });
    await batch.commit();
  });

  await suite.test('all four active roles can read only published questions without reading private profiles', async () => {
    for (const db of [admin, professor, student, highschool]) {
      assert.deepEqual(ids(await assertSucceeds(list(db, published))), ['c', 'b']);
      await assertSucceeds(getDocFromServer(ref(db, 'a')));
      await assertFails(getDocFromServer(ref(db, 'hidden')));
      await assertFails(list(db));
      await assertFails(list(db, where('status', 'in', ['PUBLISHED', 'HIDDEN'])));
      await assertFails(getDocFromServer(doc(db, 'answers', 'answer')));
    }
    await assertFails(getDocFromServer(doc(student, 'users', authorId)));
    for (const db of [absent, banned, malformed, anonymous]) {
      await assertFails(list(db, published));
      await assertFails(getDocFromServer(ref(db, 'a')));
    }
  });

  await suite.test('exact published lookup, pagination tie-breaker, and school/tag query shapes', async () => {
    const lookup = (id) => getDocsFromServer(query(collection(student, 'questions'),
      where(documentId(), '==', id), published, limit(1)));
    assert.deepEqual(ids(await assertSucceeds(lookup('c'))), ['c']);
    assert.ok((await assertSucceeds(lookup('hidden'))).empty);
    assert.ok((await assertSucceeds(lookup('missing'))).empty);
    assert.deepEqual(ids(await assertSucceeds(list(student, published, where('schoolId', '==', schoolId)))), ['c', 'a']);
    assert.deepEqual(ids(await assertSucceeds(list(student, published, where('tags', 'array-contains', 'upis')))), ['b']);
    assert.deepEqual(ids(await assertSucceeds(list(student, published,
      where('schoolId', '==', schoolId), where('tags', 'array-contains', 'radionice')))), ['c', 'a']);
    const more = query(collection(student, 'questions'), published, orderBy('createdAt', 'desc'),
      orderBy(documentId(), 'desc'), startAfter(now, 'b'), limit(2));
    assert.deepEqual(ids(await assertSucceeds(getDocsFromServer(more))), ['a']);
  });

  await suite.test('only active high-school students can publish with server-owned fields', async () => {
    for (const [db, uid] of [
      [admin, 'admin'], [professor, 'professor'], [student, 'student'], [absent, 'unknown'],
      [banned, 'banned'], [malformed, 'invalid'], [anonymous, authorId],
      [client('student', { role: 'HIGHSCHOOL_STUDENT' }), 'student'],
    ]) await assertFails(create(db, 'denied', { authorId: uid }));

    await assertSucceeds(create(highschool, 'valid-with-school', { schoolId }));
    await assertSucceeds(create(highschool, 'valid-no-school', { tags: [], schoolId: null, acceptedAnswerId: null }));
    const stored = (await assertSucceeds(getDocFromServer(ref(student, 'valid-with-school')))).data();
    assert.equal(stored.authorId, authorId);
    assert.equal(stored.publishedAnswerCount, 0);
    assert.ok(stored.createdAt.isEqual(stored.updatedAt));
    for (const db of [highschool, admin]) {
      await assertFails(updateDoc(ref(db, 'valid-with-school'), { title: 'Promena', updatedAt: serverTimestamp() }));
      await assertFails(deleteDoc(ref(db, 'valid-with-school')));
    }
  });

  await suite.test('rejects malformed questions, forged fields, and dangling school references', async () => {
    for (const fields of [
      { authorId: 'student' }, { publishedAnswerCount: 1 }, { publishedAnswerCount: '0' },
      { acceptedAnswerId: 'answer' }, { status: 'HIDDEN' }, { createdAt: now }, { updatedAt: now },
      { title: ' \n\t\u00a0' }, { title: 'a'.repeat(121) }, { body: true }, { body: 'a'.repeat(3001) },
      { tags: 'upis' }, { tags: ['upis', 'upis'] }, { tags: ['Upis'] },
      { tags: ['a'.repeat(25)] }, { tags: ['a', 'b', 'c', 'd', 'e', 'f'] },
      { tags: ['a', 'b', 'c', 'd', 5] }, { schoolId: 'missing' }, { schoolId: 'invalid/id' },
      { authorDisplayName: 'Forged name' },
    ]) await assertFails(create(highschool, 'bad', fields));
    const { body, ...incomplete } = question({ createdAt: serverTimestamp(), updatedAt: serverTimestamp() });
    await assertFails(setDoc(ref(highschool, 'incomplete'), incomplete));
  });
});
