import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import test from 'node:test';
import { promisify } from 'node:util';
import { Timestamp } from 'firebase-admin/firestore';
import { localAdminSdk } from '../src/adminSdk.js';
import { bootstrapMarkerPath, privilegedAccounts } from '../src/privilegedAccounts.js';

const project = 'demo-asta-sad-fb07';
const authOrigin = 'http://127.0.0.1:9099';
const functionOrigin = `http://127.0.0.1:5001/${project}/us-central1`;
const bootstrapCli = fileURLToPath(new URL('../scripts/bootstrap-admin.js', import.meta.url));
const execute = promisify(execFile);
const { auth, db } = localAdminSdk(project);
const users = db.collection('users');

const email = () => `fb07-${randomUUID()}@example.invalid`;
const bootstrap = (uid, env = process.env, projectId = project) =>
  execute(process.execPath, [bootstrapCli, '--project', projectId, '--uid', uid], { env });

async function newLocalCaller() {
  const address = email();
  const response = await fetch(`${authOrigin}/identitytoolkit.googleapis.com/v1/accounts:signUp?key=local-test`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ email: address, password: randomUUID(), returnSecureToken: true }),
    signal: AbortSignal.timeout(10_000),
  });
  assert.equal(response.status, 200, 'Local Auth test account could not be created');
  const { localId: uid, idToken } = await response.json();
  await auth.updateUser(uid, { displayName: 'Local test account', emailVerified: true });
  return { uid, idToken };
}

async function call(name, data, token) {
  const response = await fetch(`${functionOrigin}/${name}`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: JSON.stringify({ data }),
    signal: AbortSignal.timeout(30_000),
  });
  return { status: response.status, body: await response.json() };
}

async function expectRejection(name, data, token, status, error) {
  const response = await call(name, data, token);
  assert.equal(response.status, status);
  assert.equal(response.body.error?.status, error);
}

function provisioning(role, schoolId) {
  return { email: email(), displayName: 'Local managed account', role, ...(schoolId ? { schoolId } : {}) };
}

async function authCall(method, data) {
  const response = await fetch(`${authOrigin}/identitytoolkit.googleapis.com/v1/accounts:${method}?key=local-test`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(data),
    signal: AbortSignal.timeout(10_000),
  });
  return { status: response.status, body: await response.json() };
}

async function onboard(address, uid) {
  const reset = await authCall('sendOobCode', { requestType: 'PASSWORD_RESET', email: address });
  assert.equal(reset.status, 200);
  const codes = await fetch(`${authOrigin}/emulator/v1/projects/${project}/oobCodes`, {
    signal: AbortSignal.timeout(10_000),
  });
  assert.equal(codes.status, 200);
  const { oobCodes } = await codes.json();
  const code = oobCodes.findLast((entry) => entry.email === address && entry.requestType === 'PASSWORD_RESET');
  assert.ok(code, 'Expected an emulator password-reset code for the provisioned account.');
  const password = randomUUID();
  assert.equal((await authCall('resetPassword', { oobCode: code.oobCode, newPassword: password })).status, 200);
  const login = await authCall('signInWithPassword', { email: address, password, returnSecureToken: true });
  assert.equal(login.status, 200);
  assert.equal(login.body.localId, uid);
  return { token: login.body.idToken, password };
}

const revision = ({ updatedAt }) => ({ seconds: updatedAt.seconds, nanoseconds: updatedAt.nanoseconds });

test('FB-07 uses isolated emulators and enforces its privileged write boundary', async (suite) => {
  assert.equal((await db.doc(bootstrapMarkerPath).get()).exists, false, 'Start with fresh emulator data');
  assert.equal((await users.limit(1).get()).empty, true, 'Start with fresh emulator data');
  const first = await newLocalCaller();
  const second = await newLocalCaller();
  let admin;
  let ordinary;

  await suite.test('operator CLI rejects missing endpoints, non-loopback hosts and mismatched projects', async () => {
    const { FIREBASE_AUTH_EMULATOR_HOST: authHost, FIRESTORE_EMULATOR_HOST: firestoreHost, ...withoutHosts } = process.env;
    await assert.rejects(bootstrap(first.uid, { ...withoutHosts, FIREBASE_AUTH_EMULATOR_HOST: authHost }), /loopback/);
    await assert.rejects(bootstrap(first.uid, { ...withoutHosts, FIRESTORE_EMULATOR_HOST: firestoreHost }), /loopback/);
    await assert.rejects(bootstrap(first.uid, {
      ...process.env,
      FIREBASE_AUTH_EMULATOR_HOST: '192.0.2.1:9099',
    }), /loopback/);
    await assert.rejects(bootstrap(first.uid, { ...process.env, GCLOUD_PROJECT: 'wrong-project' }), /must match/);
    await assert.rejects(bootstrap(first.uid, process.env, 'wrong-project'), /supported local/);
    await assert.rejects(bootstrap(randomUUID()), /does not exist/);
    assert.equal((await db.doc(bootstrapMarkerPath).get()).exists, false);
  });

  await suite.test('concurrent bootstrap has one winner and cannot run again', async () => {
    const outcomes = await Promise.allSettled([bootstrap(first.uid), bootstrap(second.uid)]);
    assert.deepEqual(outcomes.map((outcome) => outcome.status).sort(), ['fulfilled', 'rejected']);
    const marker = (await db.doc(bootstrapMarkerPath).get()).data();
    admin = [first, second].find((caller) => caller.uid === marker.uid);
    ordinary = admin === first ? second : first;
    assert.ok(admin);
    assert.ok(marker.createdAt);
    const admins = await users.where('role', '==', 'ADMIN').get();
    assert.deepEqual(admins.docs.map((profile) => profile.id), [admin.uid]);
    assert.equal(admins.docs[0].data().status, 'ACTIVE');
    await assert.rejects(bootstrap(ordinary.uid), /already completed/);
  });

  await users.doc(ordinary.uid).create({
    role: 'HIGHSCHOOL_STUDENT',
    status: 'ACTIVE',
    schoolId: 'school-one',
  });
  await db.collection('schools').doc('school-one').create({ name: 'Fictional School One' });
  await db.collection('schools').doc('school-two').create({ name: 'Fictional School Two' });

  await suite.test('unauthenticated and ordinary users cannot create accounts or edit identity', async () => {
    const requested = provisioning('ADMIN');
    await expectRejection('createPrivilegedAccount', requested, null, 401, 'UNAUTHENTICATED');
    await expectRejection('createPrivilegedAccount', requested, ordinary.idToken, 403, 'PERMISSION_DENIED');
    await assert.rejects(auth.getUserByEmail(requested.email), { code: 'auth/user-not-found' });
    await expectRejection('updateManagedIdentity', {
      uid: ordinary.uid, role: 'ADMIN',
    }, ordinary.idToken, 403, 'PERMISSION_DENIED');
    await expectRejection('updateManagedIdentity', {
      uid: ordinary.uid, schoolId: 'school-two',
    }, ordinary.idToken, 403, 'PERMISSION_DENIED');
  });

  await suite.test('direct client writes cannot change role, status or school', async () => {
    const url = `http://127.0.0.1:8080/v1/projects/${project}/databases/(default)/documents/users/${ordinary.uid}`;
    for (const [field, value] of [['role', 'ADMIN'], ['status', 'BANNED'], ['schoolId', 'school-two']]) {
      const response = await fetch(`${url}?updateMask.fieldPaths=${field}`, {
        method: 'PATCH',
        headers: { Authorization: `Bearer ${ordinary.idToken}`, 'Content-Type': 'application/json' },
        body: JSON.stringify({ fields: { [field]: { stringValue: value } } }),
        signal: AbortSignal.timeout(10_000),
      });
      assert.equal(response.status, 403);
    }
    assert.deepEqual((await users.doc(ordinary.uid).get()).data(), {
      role: 'HIGHSCHOOL_STUDENT', status: 'ACTIVE', schoolId: 'school-one',
    });
  });

  let managedAdmin;
  let professor;
  await suite.test('active administrator provisions and onboards all four roles without promoting duplicate emails', async () => {
    for (const role of ['PROFESSOR', 'STUDENT', 'ADMIN', 'HIGHSCHOOL_STUDENT']) {
      const data = provisioning(role, role === 'PROFESSOR' ? 'school-one' : undefined);
      const response = await call('createPrivilegedAccount', data, admin.idToken);
      assert.equal(response.status, 200);
      const { uid } = response.body.result;
      if (role === 'ADMIN') managedAdmin = uid;
      if (role === 'PROFESSOR') professor = uid;
      const profile = (await users.doc(uid).get()).data();
      assert.equal(profile.role, role);
      assert.equal(profile.status, 'ACTIVE');
      assert.equal(profile.schoolId, data.schoolId);
      assert.equal(profile.email, data.email);
      assert.ok(profile.createdAt && profile.updatedAt);
      const account = await auth.getUser(uid);
      assert.equal(account.disabled, false);
      assert.equal(account.customClaims, undefined);
      assert.equal((await db.doc(`_managedAccountLifecycle/${uid}`).get()).exists, false);
      await onboard(data.email, uid);
    }
    const existingEmail = (await auth.getUser(ordinary.uid)).email;
    await expectRejection('createPrivilegedAccount', {
      email: existingEmail, displayName: 'Duplicate', role: 'ADMIN',
    }, admin.idToken, 409, 'ALREADY_EXISTS');
    assert.equal((await users.doc(ordinary.uid).get()).data().role, 'HIGHSCHOOL_STUDENT');
  });

  await suite.test('admin edits another account only and input allowlists reject invalid profiles', async () => {
    await expectRejection('updateManagedIdentity', {
      uid: admin.uid, role: 'STUDENT',
    }, admin.idToken, 403, 'PERMISSION_DENIED');
    await expectRejection('updateManagedIdentity', {
      uid: admin.uid, schoolId: 'school-two',
    }, admin.idToken, 403, 'PERMISSION_DENIED');
    await expectRejection('updateManagedIdentity', {
      uid: professor, status: 'BANNED',
    }, admin.idToken, 400, 'INVALID_ARGUMENT');
    await expectRejection('updateManagedIdentity', {
      uid: professor, role: 'ROOT',
    }, admin.idToken, 400, 'INVALID_ARGUMENT');
    await expectRejection('updateManagedIdentity', {
      uid: professor, schoolId: null,
    }, admin.idToken, 400, 'INVALID_ARGUMENT');
    await expectRejection('createPrivilegedAccount', provisioning('PROFESSOR'), admin.idToken,
      400, 'INVALID_ARGUMENT');
    const invalidSchool = provisioning('PROFESSOR', 'missing-school');
    await expectRejection('createPrivilegedAccount', invalidSchool, admin.idToken, 400, 'INVALID_ARGUMENT');
    await assert.rejects(auth.getUserByEmail(invalidSchool.email), { code: 'auth/user-not-found' });
    const response = await call('updateManagedIdentity', { uid: professor, schoolId: 'school-two' }, admin.idToken);
    assert.equal(response.status, 200);
    assert.equal((await users.doc(professor).get()).data().schoolId, 'school-two');
  });

  await suite.test('banned and demoted callers with an existing token are denied', async () => {
    await users.doc(admin.uid).update({ status: 'BANNED' });
    await expectRejection('createPrivilegedAccount', provisioning('ADMIN'), admin.idToken, 403, 'PERMISSION_DENIED');
    await users.doc(admin.uid).update({ status: 'ACTIVE', role: 'STUDENT' });
    await expectRejection('updateManagedIdentity', { uid: professor, schoolId: 'school-one' }, admin.idToken,
      403, 'PERMISSION_DENIED');
    await users.doc(admin.uid).update({ role: 'ADMIN' });
  });

  await suite.test('authorization is rechecked after disabled Auth creation', async () => {
    const input = provisioning('STUDENT');
    const interceptedAuth = {
      getUser: auth.getUser.bind(auth),
      deleteUser: auth.deleteUser.bind(auth),
      async createUser(fields) {
        const created = await auth.createUser(fields);
        assert.equal(created.disabled, true);
        await users.doc(managedAdmin).update({ role: 'STUDENT' });
        return created;
      },
    };
    await assert.rejects(privilegedAccounts({ auth: interceptedAuth, db }).createPrivilegedAccount(managedAdmin, input),
      { code: 'permission-denied' });
    await assert.rejects(auth.getUserByEmail(input.email), { code: 'auth/user-not-found' });
  });

  await suite.test('uncertain profile commits and failed activation never enable a partial account', async () => {
    const profileFailure = provisioning('STUDENT');
    const failingDb = {
      collection: db.collection.bind(db),
      async runTransaction() { throw new Error('Simulated Firestore failure'); },
    };
    await assert.rejects(privilegedAccounts({ auth, db: failingDb }).createPrivilegedAccount(admin.uid, profileFailure),
      { code: 'internal' });
    const uncommitted = await auth.getUserByEmail(profileFailure.email);
    assert.equal(uncommitted.disabled, true);
    assert.equal((await users.doc(uncommitted.uid).get()).exists, false);

    const activationFailure = provisioning('STUDENT');
    const failingAuth = {
      getUser: auth.getUser.bind(auth),
      createUser: auth.createUser.bind(auth),
      async updateUser() { throw new Error('Simulated Auth failure'); },
    };
    await assert.rejects(privilegedAccounts({ auth: failingAuth, db }).createPrivilegedAccount(admin.uid, activationFailure),
      { code: 'internal' });
    const committed = await auth.getUserByEmail(activationFailure.email);
    assert.equal(committed.disabled, true);
    assert.equal((await users.doc(committed.uid).get()).data().role, 'STUDENT');
  });

  await suite.test('catalog deletion requires an active administrator and blocks incoming references', async () => {
    const school = db.doc('schools/catalog-delete-school');
    const program = db.doc('programs/catalog-delete-program');
    const target = { collection: 'schools', id: school.id };
    const programTarget = { collection: 'programs', id: program.id };
    await school.create({ name: 'Catalog test school' });
    await program.create({ schoolId: school.id, title: 'Catalog test program' });
    await expectRejection('deleteCatalogEntry', target, null, 401, 'UNAUTHENTICATED');
    await expectRejection('deleteCatalogEntry', programTarget, ordinary.idToken, 403, 'PERMISSION_DENIED');
    await expectRejection('deleteCatalogEntry', { collection: 'users', id: ordinary.uid }, admin.idToken, 400, 'INVALID_ARGUMENT');
    await expectRejection('deleteCatalogEntry', target, admin.idToken, 400, 'FAILED_PRECONDITION');

    const participant = users.doc('catalog-delete-participant');
    await participant.create({ schoolId: school.id, programId: program.id });
    await expectRejection('deleteCatalogEntry', programTarget, admin.idToken, 400, 'FAILED_PRECONDITION');
    await participant.delete();
    assert.equal((await call('deleteCatalogEntry', programTarget, admin.idToken)).status, 200);
    assert.equal((await program.get()).exists, false);

    for (const collection of ['users', 'activities', 'questions']) {
      const reference = db.collection(collection).doc('catalog-delete-reference');
      await reference.create({ schoolId: school.id });
      await expectRejection('deleteCatalogEntry', target, admin.idToken, 400, 'FAILED_PRECONDITION');
      await reference.delete();
    }
    const adminProfile = users.doc(admin.uid);
    await adminProfile.update({ status: 'BANNED' });
    await expectRejection('deleteCatalogEntry', target, admin.idToken, 403, 'PERMISSION_DENIED');
    await adminProfile.update({ status: 'ACTIVE' });
    assert.equal((await call('deleteCatalogEntry', target, admin.idToken)).status, 200);
    assert.equal((await school.get()).exists, false);
  });

  await suite.test('archived schools reject new assignments while existing identity links remain valid', async () => {
    const archive = db.doc('schools/catalog-archive-assignment');
    const schoolId = archive.id;
    await archive.create({ name: 'Historical school' });
    const assigned = await privilegedAccounts({ auth, db }).createPrivilegedAccount(admin.uid, {
      ...provisioning('PROFESSOR'), schoolId,
    });
    await archive.update({ archivedAt: Timestamp.now(), archivedFromUpdatedAt: Timestamp.now() });
    const service = privilegedAccounts({ auth, db });
    await assert.rejects(service.createPrivilegedAccount(admin.uid, {
      ...provisioning('PROFESSOR'), schoolId,
    }), { code: 'invalid-argument' });
    await assert.rejects(service.updateManagedIdentity(admin.uid, {
      uid: ordinary.uid, schoolId,
    }), { code: 'invalid-argument' });
    await service.updateManagedIdentity(admin.uid, { uid: assigned.uid, displayName: 'Istorijski nalog' });
    assert.equal((await users.doc(assigned.uid).get()).get('schoolId'), schoolId);
    const archivedProgram = db.doc('programs/catalog-archived');
    await archivedProgram.create({ schoolId, title: 'Historical program', archivedAt: Timestamp.now() });
    await expectRejection('deleteCatalogEntry', { collection:'programs', id: archivedProgram.id },
      admin.idToken, 400, 'FAILED_PRECONDITION');
  });

  await suite.test('ID-06 edits, bans, reactivates and deactivates while preserving UID references', async () => {
    const input = provisioning('STUDENT');
    const { uid } = (await call('createPrivilegedAccount', input, admin.idToken)).body.result;
    const { token, password } = await onboard(input.email, uid);
    const target = users.doc(uid);
    const status = (action, current, caller = admin.idToken) => call(
      'changeManagedAccountStatus', { uid, action, revision: revision(current) }, caller,
    );
    const previous = (await target.get()).data();
    await expectRejection('changeManagedAccountStatus', { uid, action: 'BAN', revision: revision(previous) },
      ordinary.idToken, 403, 'PERMISSION_DENIED');
    const own = (await users.doc(admin.uid).get()).data();
    await expectRejection('changeManagedAccountStatus', {
      uid: admin.uid, action: 'BAN', revision: revision(own),
    }, admin.idToken, 403, 'PERMISSION_DENIED');
    let response = await call('updateManagedIdentity', {
      uid, displayName: 'Edited profile', role: 'PROFESSOR', schoolId: 'school-one', phone: '+381 00 000 000',
      revision: revision(previous),
    }, admin.idToken);
    assert.equal(response.status, 200);
    const edited = (await target.get()).data();
    assert.equal(edited.displayName, 'Edited profile');
    assert.equal(edited.role, 'PROFESSOR');
    assert.equal(edited.schoolId, 'school-one');
    assert.equal(edited.phone, '+381 00 000 000');
    assert.ok(edited.createdAt.isEqual(previous.createdAt));
    response = await status('BAN', previous);
    assert.equal(response.body.error.details, 'STALE_PROFILE');
    assert.equal((await status('BAN', edited)).status, 200);
    const banned = (await target.get()).data();
    assert.equal(banned.status, 'BANNED');
    assert.equal((await auth.getUser(uid)).disabled, false);
    const catalog = await fetch(`http://127.0.0.1:8080/v1/projects/${project}/databases/(default)/documents/schools/school-one`, {
      headers: { Authorization: `Bearer ${token}` },
      signal: AbortSignal.timeout(10_000),
    });
    assert.equal(catalog.status, 403);
    assert.equal((await status('REACTIVATE', banned)).status, 200);
    const active = (await target.get()).data();
    assert.equal(active.status, 'ACTIVE');
    const enrollment = db.doc('enrollments/id06-history');
    await enrollment.create({ studentId: uid });
    assert.equal((await status('DEACTIVATE', active)).status, 200);
    assert.equal((await target.get()).get('status'), 'BANNED');
    assert.equal((await enrollment.get()).get('studentId'), uid);
    assert.equal((await auth.getUser(uid)).disabled, true);
    assert.equal((await authCall('signInWithPassword', { email: input.email, password, returnSecureToken: true })).status, 400);
    const state = await call('getManagedAccountState', { uid }, admin.idToken);
    assert.deepEqual(state.body.result, { uid, lifecycle: 'REMOVED', canSignIn: false });
    assert.equal((await status('REACTIVATE', (await target.get()).data())).status, 400);
  });

  await suite.test('concurrent mutual bans cannot disable the last active admin', async () => {
    const input = provisioning('ADMIN');
    const { uid } = (await call('createPrivilegedAccount', input, admin.idToken)).body.result;
    const { token } = await onboard(input.email, uid);
    const first = users.doc(admin.uid);
    const second = users.doc(uid);
    const [a, b] = await Promise.all([first.get(), second.get()]);
    const outcomes = await Promise.all([
      call('changeManagedAccountStatus', { uid, action: 'BAN', revision: revision(b.data()) }, admin.idToken),
      call('changeManagedAccountStatus', { uid: admin.uid, action: 'BAN', revision: revision(a.data()) }, token),
    ]);
    assert.deepEqual(outcomes.map(({ status }) => status).sort(), [200, 403]);
    const administrators = await users.where('role', '==', 'ADMIN').get();
    assert.equal(administrators.docs.filter((profile) => profile.get('status') === 'ACTIVE').length, 1);
    // Restore the original fixture for the following bootstrap-marker check.
    await first.update({ status: 'ACTIVE' });
    await second.delete();
    await auth.deleteUser(uid);
  });

  await suite.test('bootstrap marker survives removal of the first administrator', async () => {
    await users.doc(admin.uid).delete();
    assert.equal((await users.where('role', '==', 'ADMIN').limit(1).get()).empty, true);
    await assert.rejects(bootstrap(ordinary.uid), /already completed/);
    assert.equal((await db.doc(bootstrapMarkerPath).get()).data().uid, admin.uid);
  });
});
