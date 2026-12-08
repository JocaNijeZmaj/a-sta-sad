import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import {
  collection, deleteDoc, doc, documentId, getDocFromServer, getDocsFromServer, limit, orderBy, query, serverTimestamp, startAfter,
  setDoc, Timestamp, updateDoc, where, writeBatch,
} from 'firebase/firestore';

const scoped = process.env.SPARK_CLOUD_ENROLLMENT_RULES === '1';
const projectId = 'demo-asta-sad-fb09';
const roles = {
  admin: 'ADMIN',
  professor: 'PROFESSOR',
  student: 'STUDENT',
  highschool: 'HIGHSCHOOL_STUDENT',
};
const existingTime = Timestamp.fromMillis(1000);
const audit = { createdAt: existingTime, updatedAt: existingTime };
const school = { name: 'Fictional Seed School', city: 'Example Town', description: 'Local test catalog.' };
const program = { schoolId: 'school-one', title: 'Fictional Program', description: 'Local test program.' };
const stamps = () => ({ createdAt: serverTimestamp(), updatedAt: serverTimestamp() });
const update = (values) => ({ ...values, updatedAt: serverTimestamp() });
const user = (uid, role, fields = {}) => ({
  displayName: uid, email: `${uid}@example.invalid`, role, status: 'ACTIVE', ...audit, ...fields,
});

test('FB-09 client permissions on a fresh, isolated Firestore emulator', async (suite) => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId, 'Start this suite with the dedicated demo project.');
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
  const path = scoped ? '../../../firebase/spark-enrollment/firestore.rules' : '../../../firestore.rules';
  const rules = await readFile(new URL(path, import.meta.url), 'utf8');
  const env = await initializeTestEnvironment({ projectId, firestore: { host: '127.0.0.1', port: 8080, rules } });
  suite.after(() => env.cleanup());
  const client = (uid, claims) => env.authenticatedContext(uid, claims).firestore();
  const admin = client('admin');
  const banned = client('banned', { role: 'ADMIN', status: 'ACTIVE' });
  const anonymous = env.unauthenticatedContext().firestore();
  const missing = client('missing', { role: 'ADMIN' });
  const malformed = [
    ['bad-role', { role: 'SUPER_ADMIN' }],
    ['bad-status', { status: false }],
    ['missing-status', {}],
    ['bad-school', { schoolId: 123 }],
    ['unknown-school', { schoolId: 'no-school' }],
    ['wrong-program', { schoolId: 'school-two', programId: 'program-one' }],
    ['bad-audit', { createdAt: 'yesterday' }],
    ['missing-professor-school', { role: 'PROFESSOR' }],
  ];
  const get = (db, path) => getDocFromServer(doc(db, path));
  const list = (db, path) => getDocsFromServer(collection(db, path));
  const createSchool = (db, id, values = {}) => setDoc(doc(db, 'schools', id), { ...school, ...stamps(), ...values });
  const createProgram = (db, id, values = {}) => setDoc(doc(db, 'programs', id), { ...program, ...stamps(), ...values });

  await env.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    assert.ok((await list(db, 'users')).empty, 'Expected fresh emulator data');
    const batch = writeBatch(db);
    for (const id of ['school-one', 'school-two']) batch.set(doc(db, 'schools', id), { ...school, ...audit });
    batch.set(doc(db, 'programs/program-one'), { ...program, ...audit });
    for (const [uid, role] of Object.entries(roles)) {
      batch.set(doc(db, 'users', uid), user(uid, role, role === 'PROFESSOR' ? { schoolId: 'school-one' } : {}));
    }
    batch.set(doc(db, 'users/banned'), user('banned', 'ADMIN', { status: 'BANNED' }));
    for (const [uid, fields] of malformed) {
      const profile = user(uid, 'ADMIN', fields);
      if (uid === 'missing-status') delete profile.status;
      batch.set(doc(db, 'users', uid), profile);
    }
    for (const name of ['enrollments', 'questions', 'answers', 'answerVotes', 'reports', '_internal', '_managedAccountLifecycle']) {
      batch.set(doc(db, name, 'fixture'), { private: true });
    }
    await batch.commit();
  });

  await suite.test('all four active roles can get their profile and read both schools and program queries', async () => {
    for (const uid of Object.keys(roles)) {
      const db = client(uid);
      assert.equal((await assertSucceeds(get(db, `users/${uid}`))).get('role'), roles[uid]);
      assert.ok((await assertSucceeds(get(db, 'schools/school-two'))).exists());
      assert.ok((await assertSucceeds(get(db, 'programs/program-one'))).exists());
      assert.equal((await assertSucceeds(list(db, 'schools'))).size, 2);
      const filtered = query(collection(db, 'programs'), where('schoolId', '==', 'school-one'));
      assert.equal((await assertSucceeds(getDocsFromServer(filtered))).size, 1);
    }
  });

  await suite.test('admin can read and list users; a forged claim cannot authorize cross-user reads or listing', async () => {
    assert.ok((await assertSucceeds(get(admin, 'users/banned'))).exists());
    assert.ok((await assertSucceeds(list(admin, 'users'))).size >= 5);
    for (const uid of ['professor', 'student', 'highschool']) {
      const db = client(uid, { role: 'ADMIN', schoolId: 'school-two' });
      await assertFails(get(db, 'users/admin'));
      await assertFails(list(db, 'users'));
      await assertFails(getDocsFromServer(query(collection(db, 'users'), where('email', '==', `${uid}@example.invalid`))));
    }
  });

  await suite.test('ID-06 user pagination is allowed only for current active admins', async () => {
    const first = (db) => query(collection(db, 'users'), orderBy(documentId()), limit(2));
    const page = await assertSucceeds(getDocsFromServer(first(admin)));
    const lastUid = page.docs.at(-1).id;
    const next = query(collection(admin, 'users'), orderBy(documentId()), startAfter(lastUid), limit(2));
    const remaining = await assertSucceeds(getDocsFromServer(next));
    assert.equal(page.size, 2);
    assert.equal(remaining.size, 2);
    assert.ok(remaining.docs.every((row) => row.id > lastUid));
    for (const caller of [banned, anonymous, missing, client('highschool'), client('student'), client('professor')]) {
      await assertFails(getDocsFromServer(first(caller)));
    }
  });

  await suite.test('unauthenticated, missing, banned and malformed callers cannot access protected data', async () => {
    assert.equal((await assertSucceeds(get(banned, 'users/banned'))).get('status'), 'BANNED');
    assert.equal((await assertSucceeds(get(missing, 'users/missing'))).exists(), false);
    for (const db of [anonymous, missing, banned, ...malformed.map(([uid]) => client(uid))]) {
      await assertFails(list(db, 'users'));
      await assertFails(get(db, 'users/student'));
      await assertFails(get(db, 'schools/school-one'));
      await assertFails(list(db, 'programs'));
      await assertFails(createSchool(db, 'denied'));
    }
    await assertFails(updateDoc(doc(banned, 'users/banned'), update({ displayName: 'Banned update' })));
  });

  await suite.test('active owners can edit only their name and phone with a server timestamp', async () => {
    for (const uid of Object.keys(roles)) {
      const db = client(uid);
      const own = doc(db, 'users', uid);
      const updateOwn = updateDoc(own, update({ displayName: 'New display name', phone: '+000000000' }));
      if (scoped) {
        await assertFails(updateOwn);
        continue;
      }
      await assertSucceeds(updateOwn);
      assert.equal((await assertSucceeds(getDocFromServer(own))).get('phone'), '+000000000');
      await assertSucceeds(updateDoc(own, update({ phone: null })));
    }
    const db = client('professor');
    const own = doc(db, 'users/professor');
    for (const changes of [
      { role: 'ADMIN' }, { status: 'BANNED' }, { schoolId: 'school-two' }, { programId: 'program-one' },
      { email: 'new@example.invalid' }, { createdAt: serverTimestamp() }, { flags: {} },
      { phone: 2 }, { displayName: '' }, { updatedAt: existingTime },
    ]) {
      await assertFails(updateDoc(own, { ...update({ displayName: 'Attempted update' }), ...changes }));
    }
    await assertFails(updateDoc(own, { displayName: 'Missing server timestamp' }));
    await assertFails(updateDoc(doc(admin, 'users/student'), update({ displayName: 'Cross-user edit' })));
    await assertFails(updateDoc(doc(client('student'), 'users/professor'), update({ phone: 'Cross-user edit' })));
    await assertFails(updateDoc(doc(admin, 'users/admin'), update({ role: 'PROFESSOR', schoolId: 'school-one' })));
    await assertFails(setDoc(doc(admin, 'users/new-account'), user('new-account', 'ADMIN')));
    await assertFails(deleteDoc(doc(admin, 'users/student')));
  });

  await suite.test('active admins can create and edit schools and programs, including an atomic parent/child create', async () => {
    await assertSucceeds(createSchool(admin, 'admin-created', { website: 'https://school.example.invalid' }));
    await assertSucceeds(updateDoc(doc(admin, 'schools/admin-created'), update({ city: 'Other Town', website: null })));
    await assertSucceeds(createProgram(admin, 'admin-program', { schoolId: 'admin-created' }));
    await assertSucceeds(updateDoc(doc(admin, 'programs/admin-program'), update({ title: 'New title' })));
    const batch = writeBatch(admin);
    batch.set(doc(admin, 'schools/atomic-school'), { ...school, ...stamps() });
    batch.set(doc(admin, 'programs/atomic-program'), { ...program, schoolId: 'atomic-school', ...stamps() });
    await assertSucceeds(batch.commit());
    assert.equal((await assertSucceeds(get(admin, 'programs/admin-program'))).get('title'), 'New title');
  });

  await suite.test('catalog writes require a current admin and a valid schema, timestamps, and parent school', async () => {
    for (const uid of ['professor', 'student', 'highschool']) {
      const db = client(uid);
      await assertFails(createSchool(db, 'unauthorized'));
      await assertFails(createProgram(db, 'unauthorized'));
      await assertFails(updateDoc(doc(db, 'schools/school-one'), update({ city: 'Unauthorized' })));
      await assertFails(updateDoc(doc(db, 'programs/program-one'), update({ title: 'Unauthorized' })));
    }
    for (const changes of [{ name: '' }, { description: null }, { website: 5 }, { uid: 'bad' }, { createdAt: existingTime }]) {
      await assertFails(createSchool(admin, 'invalid-school', changes));
    }
    for (const changes of [{ schoolId: 'missing' }, { schoolId: 'a/b' }, { schoolId: 1 }, { title: false }, { extra: true }]) {
      await assertFails(createProgram(admin, 'invalid-program', changes));
    }
    await assertFails(setDoc(doc(admin, 'schools/incomplete'), { name: 'Missing fields', ...stamps() }));
    await assertFails(updateDoc(doc(admin, 'programs/program-one'), update({ schoolId: 'school-two' })));
    await assertFails(updateDoc(doc(admin, 'schools/school-one'), update({ createdAt: serverTimestamp() })));
    await assertFails(deleteDoc(doc(admin, 'programs/admin-program')));
    await assertFails(deleteDoc(doc(admin, 'schools/admin-created')));
  });

  await suite.test('all other collections and nested data stay deny-by-default even for admins', async () => {
    for (const path of ['enrollments/fixture', 'questions/fixture', 'answers/fixture',
      'answerVotes/fixture', 'reports/fixture', '_internal/fixture', '_managedAccountLifecycle/fixture', 'schools/school-one/private/entry']) {
      await assertFails(get(admin, path));
      await assertFails(setDoc(doc(admin, path), { allowed: false }));
    }
  });

  await suite.test('existing admin sessions lose authorization immediately on status change', async () => {
    await env.withSecurityRulesDisabled(async (context) =>
      updateDoc(doc(context.firestore(), 'users/admin'), { status: 'BANNED', updatedAt: serverTimestamp() }));
    await assertFails(list(admin, 'users'));
    await assertFails(createSchool(admin, 'formerly-admin'));
    assert.equal((await assertSucceeds(get(admin, 'users/admin'))).get('status'), 'BANNED');
  });
});
