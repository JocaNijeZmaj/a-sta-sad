import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { initializeTestEnvironment } from '@firebase/rules-unit-testing';
import { deleteApp, initializeApp } from 'firebase/app';
import {
  applyActionCode, connectAuthEmulator, createUserWithEmailAndPassword, getAuth,
  sendEmailVerification, signInWithEmailAndPassword, signOut,
} from 'firebase/auth';
import {
  collection, connectFirestoreEmulator, doc, getDocFromServer, getDocsFromServer, getFirestore,
  runTransaction, serverTimestamp, setDoc, Timestamp, updateDoc, writeBatch,
} from 'firebase/firestore';

const projectId = 'demo-asta-sad-spark11';
const password = randomBytes(16).toString('hex');
const address = (name) => name + '@example.invalid';
const code = () => randomBytes(32).toString('hex');
const old = Timestamp.fromMillis(Date.now() - 3600_000);
const audit = { createdAt: old, updatedAt: old };
const profile = (db, uid) => doc(db, 'users', uid);
const invitation = (db, token) => doc(db, 'accountInvitations', token);
const control = (db) => doc(db, '_accountAdmin', 'writes');

test('actual Firebase Auth and Firestore account invitation and lifecycle integration', { timeout: 120_000 }, async (suite) => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId);
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
  assert.equal(process.env.FIREBASE_AUTH_EMULATOR_HOST, '127.0.0.1:9099');
  const path = process.env.SPARK_CLOUD_ENROLLMENT_RULES === '1'
    ? '../../../firebase/spark-enrollment/firestore.rules' : '../../../firestore.rules';
  const rules = await readFile(new URL(path, import.meta.url), 'utf8');
  const env = await initializeTestEnvironment({ projectId, firestore: { host: '127.0.0.1', port: 8080, rules } });
  const apps = [];
  suite.after(async () => { await Promise.all(apps.map(deleteApp)); await env.cleanup(); });
  const inspect = (fn) => env.withSecurityRulesDisabled(context => fn(context.firestore()));

  async function account(name, verify = false) {
    const app = initializeApp({ projectId, apiKey: 'local-emulator-only' }, name);
    apps.push(app);
    const auth = getAuth(app);
    connectAuthEmulator(auth, 'http://127.0.0.1:9099', { disableWarnings: true });
    const db = getFirestore(app);
    connectFirestoreEmulator(db, '127.0.0.1', 8080);
    const { user } = await createUserWithEmailAndPassword(auth, address(name), password);
    const actor = { name, auth, db, uid: user.uid };
    if (verify) await confirmEmail(actor);
    return actor;
  }

  async function confirmEmail(actor) {
    await sendEmailVerification(actor.auth.currentUser);
    const response = await fetch('http://127.0.0.1:9099/emulator/v1/projects/' + projectId + '/oobCodes');
    assert.equal(response.status, 200);
    const data = await response.json();
    const code = data.oobCodes.findLast(item => item.email === address(actor.name) && item.requestType === 'VERIFY_EMAIL');
    assert.ok(code, 'Expected a local verification message');
    await applyActionCode(actor.auth, code.oobCode);
    await actor.auth.currentUser.reload();
    assert.equal(actor.auth.currentUser.emailVerified, true);
    assert.equal((await actor.auth.currentUser.getIdTokenResult(true)).claims.email_verified, true);
  }

  async function issue(issuer, recipient, role, schoolId = null, fields = {}) {
    const token = code();
    await setDoc(invitation(issuer.db, token), {
      email: address(recipient.name), role, schoolId, displayName: recipient.name, issuerUid: issuer.uid,
      createdAt: serverTimestamp(), expiresAt: Timestamp.fromMillis(Date.now() + 120_000), ...fields,
    });
    return token;
  }

  function claim(actor, token, override = {}) {
    return runTransaction(actor.db, async tx => {
      const snapshot = await tx.get(invitation(actor.db, token));
      const invite = snapshot.data();
      const at = serverTimestamp();
      tx.set(profile(actor.db, actor.uid), {
        email: invite.email, role: invite.role, schoolId: invite.schoolId, displayName: invite.displayName,
        invitationId: token, status: 'ACTIVE', createdAt: at, updatedAt: at, ...override,
      });
      tx.update(snapshot.ref, { redeemedBy: actor.uid, redeemedAt: at });
    });
  }

  function manage(actor, uid, fields, expected) {
    return runTransaction(actor.db, async tx => {
      const target = await tx.get(profile(actor.db, uid));
      const witness = await tx.get(control(actor.db));
      const at = serverTimestamp();
      tx.update(target.ref, { ...fields, managedFromUpdatedAt: expected ?? target.get('updatedAt'), updatedAt: at });
      tx.set(witness.ref, { targetUid: uid, previousUpdatedAt: witness.get('updatedAt') ?? null, updatedAt: at });
    });
  }

  const admin = await account('admin', true);

  await suite.test('even the first verified Auth user cannot bootstrap an admin profile or self-invite', async () => {
    await inspect(async db => assert.equal((await getDocsFromServer(collection(db, 'users'))).size, 0));
    const bootstrapFields = {
      displayName: 'Admin', email: address(admin.name), role: 'ADMIN', status: 'ACTIVE',
      createdAt: serverTimestamp(), updatedAt: serverTimestamp(),
    };
    await assert.rejects(setDoc(profile(admin.db, admin.uid), bootstrapFields), { code: 'permission-denied' });
    await assert.rejects(issue(admin, admin, 'ADMIN'), { code: 'permission-denied' });
    assert.equal((await getDocFromServer(profile(admin.db, admin.uid))).exists(), false);
  });

  const student = await account('student');
  const professor = await account('professor', true);
  const pupil = await account('pupil', true);
  const other = await account('other', true);
  const disposable = await account('disposable', true);

  await inspect(async db => {
    const batch = writeBatch(db);
    batch.set(doc(db, 'schools', 'school'), { name: 'School', city: 'City', description: 'Fixture', ...audit });
    batch.set(doc(db, 'schools', 'archive'), { name: 'Archived', city: 'City', description: 'Fixture',
      ...audit, archivedAt: old, archivedFromUpdatedAt: old });
    batch.set(profile(db, admin.uid), { displayName: 'Admin', email: address(admin.name), role: 'ADMIN', status: 'ACTIVE', ...audit });
    batch.set(doc(db, 'questions', 'historical'), {
      authorId: disposable.uid, title: 'Pitanje', body: 'Sadržaj', tags: [], status: 'PUBLISHED', publishedAnswerCount: 0, ...audit,
    });
    await batch.commit();
  });

  await suite.test('uninvited and unverified Auth users have no app permissions', async () => {
    assert.equal((await getDocFromServer(profile(student.db, student.uid))).exists(), false);
    await assert.rejects(getDocFromServer(doc(student.db, 'schools', 'school')), { code: 'permission-denied' });
    const token = await issue(admin, student, 'STUDENT');
    await assert.rejects(getDocFromServer(invitation(student.db, token)), { code: 'permission-denied' });
    await assert.rejects(getDocFromServer(invitation(other.db, token)), { code: 'permission-denied' });
    assert.equal(admin.auth.currentUser.uid, admin.uid);
    await confirmEmail(student);
    await assert.rejects(claim(student, token, { role: 'ADMIN' }), { code: 'permission-denied' });
    await claim(student, token);
    assert.equal((await getDocFromServer(profile(student.db, student.uid))).get('role'), 'STUDENT');
    await assert.rejects(claim(student, token), { code: 'permission-denied' });
    await assert.rejects(getDocFromServer(profile(student.db, admin.uid)), { code: 'permission-denied' });
    await assert.rejects(getDocsFromServer(collection(student.db, 'users')), { code: 'permission-denied' });
  });

  await suite.test('verified existing Auth accounts redeem professor and high-school invitations', async () => {
    await signOut(professor.auth);
    await signInWithEmailAndPassword(professor.auth, address(professor.name), password);
    await claim(professor, await issue(admin, professor, 'PROFESSOR', 'school'));
    await claim(pupil, await issue(admin, pupil, 'HIGHSCHOOL_STUDENT'));
    const result = await getDocFromServer(profile(admin.db, professor.uid));
    assert.equal(result.get('schoolId'), 'school');
    assert.equal(result.get('role'), 'PROFESSOR');
    assert.ok((await getDocsFromServer(collection(admin.db, 'users'))).size >= 4);
    await assert.rejects(updateDoc(profile(professor.db, professor.uid), { role: 'ADMIN' }), { code: 'permission-denied' });
    await assert.rejects(issue(student, other, 'ADMIN'), { code: 'permission-denied' });
    await assert.rejects(issue(admin, other, 'PROFESSOR', 'archive'), { code: 'permission-denied' });
    await assert.rejects(claim(other, code()), { code: 'permission-denied' });
    const expired = code();
    await inspect(db => setDoc(invitation(db, expired), { email: address(disposable.name),
      issuerUid: admin.uid, displayName: disposable.name, role: 'STUDENT', schoolId: null, createdAt: old, expiresAt: old }));
    await assert.rejects(claim(disposable, expired), { code: 'permission-denied' });
  });

  await suite.test('lifecycle uses exact revisions, and bans/deactivation deny app data without disabling Auth', async () => {
    await claim(disposable, await issue(admin, disposable, 'STUDENT'));
    const reference = doc(disposable.db, 'questions', 'historical');
    const initial = await getDocFromServer(profile(admin.db, disposable.uid));
    await manage(admin, disposable.uid, { status: 'BANNED' });
    await assert.rejects(getDocFromServer(reference), { code: 'permission-denied' });
    await assert.rejects(manage(admin, disposable.uid, { status: 'ACTIVE' }, initial.get('updatedAt')),
      { code: 'permission-denied' });
    await signOut(disposable.auth);
    await signInWithEmailAndPassword(disposable.auth, address(disposable.name), password);
    await manage(admin, disposable.uid, { status: 'ACTIVE' });
    assert.equal((await getDocFromServer(reference)).get('authorId'), disposable.uid);
    await assert.rejects(manage(admin, disposable.uid, { email: address(other.name) }), { code: 'permission-denied' });
    await assert.rejects(manage(admin, professor.uid, { schoolId: 'archive' }), { code: 'permission-denied' });
    await assert.rejects(manage(admin, admin.uid, { status: 'BANNED' }), { code: 'permission-denied' });
    await manage(admin, disposable.uid, { status: 'BANNED', deactivatedAt: serverTimestamp() });
    await assert.rejects(manage(admin, disposable.uid, { status: 'ACTIVE' }), { code: 'permission-denied' });
    await assert.rejects(getDocFromServer(reference), { code: 'permission-denied' });
    assert.equal((await getDocFromServer(doc(admin.db, 'questions', 'historical'))).get('authorId'), disposable.uid);
  });

  await suite.test('exact-revision role edits serialize and reject standalone privileged writes', async () => {
    const target = profile(admin.db, student.uid);
    const prior = (await getDocFromServer(target)).get('updatedAt');
    await assert.rejects(updateDoc(target, { role: 'ADMIN', updatedAt: serverTimestamp(), managedFromUpdatedAt: prior }),
      { code: 'permission-denied' });
    const outcomes = await Promise.allSettled([
      manage(admin, student.uid, { role: 'PROFESSOR', schoolId: 'school' }, prior),
      manage(admin, student.uid, { role: 'HIGHSCHOOL_STUDENT' }, prior),
    ]);
    assert.equal(outcomes.filter(outcome => outcome.status === 'fulfilled').length, 1);
    const current = (await getDocFromServer(target)).data();
    assert.ok(['PROFESSOR', 'HIGHSCHOOL_STUDENT'].includes(current.role));
    assert.equal(current.email, address(student.name));
    assert.equal(current.displayName, student.name);
  });

  await suite.test('concurrent mutual admin changes cannot leave the app without an active admin', async () => {
    await claim(other, await issue(admin, other, 'ADMIN'));
    const outcomes = await Promise.allSettled([
      manage(admin, other.uid, { status: 'BANNED' }),
      manage(other, admin.uid, { status: 'BANNED' }),
    ]);
    assert.equal(outcomes.filter(outcome => outcome.status === 'fulfilled').length, 1);
    const active = outcomes[0].status === 'fulfilled' ? admin : other;
    const blocked = active === admin ? other : admin;
    await assert.rejects(issue(blocked, pupil, 'ADMIN'), { code: 'permission-denied' });
    await assert.rejects(manage(blocked, active.uid, { role: 'STUDENT' }), { code: 'permission-denied' });
    const row = (await getDocFromServer(profile(active.db, blocked.uid))).data();
    assert.equal(row.status, 'BANNED');
    await manage(active, blocked.uid, { status: 'ACTIVE' });
  });
});
