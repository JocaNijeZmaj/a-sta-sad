import assert from 'node:assert/strict';
import test from 'node:test';
import { FieldValue, Timestamp } from 'firebase-admin/firestore';
import { privilegedAccounts } from '../src/privilegedAccounts.js';

function fixture() {
  let seconds = 100;
  const clock = () => new Timestamp(++seconds, 0);
  const profile = (role) => ({
    role, status: 'ACTIVE', displayName: 'Local fixture', email: 'fixture@example.invalid',
    createdAt: clock(), updatedAt: clock(),
  });
  const documents = new Map([
    ['users/admin', profile('ADMIN')], ['users/other-admin', profile('ADMIN')],
    ['users/student', profile('STUDENT')], ['schools/school-one', { name: 'Fixture' }],
    ['enrollments/history', { studentId: 'student' }],
  ]);
  const accounts = new Map([
    ['admin', { disabled: false }], ['other-admin', { disabled: false }], ['student', { disabled: false }],
  ]);
  const snapshot = (path) => ({
    exists: documents.has(path),
    data: () => documents.get(path),
    get: (field) => documents.get(path)?.[field],
  });
  const ref = (path) => ({
    path, id: path.split('/').at(-1),
    get: async () => snapshot(path),
    delete: async () => documents.delete(path),
  });
  function resolved(data) {
    return Object.fromEntries(Object.entries(data).map(([key, value]) => [
      key, value?.isEqual?.(FieldValue.serverTimestamp()) ? clock() : value,
    ]));
  }
  let queue = Promise.resolve();
  const db = {
    collection: (path) => ({ doc: (id) => ref(`${path}/${id}`) }),
    runTransaction(callback) {
      const transaction = queue.then(async () => {
        const writes = [];
        const result = await callback({
          get: async ({ path }) => snapshot(path),
          create: ({ path }, data) => writes.push(() => documents.set(path, resolved(data))),
          update: ({ path }, data) => writes.push(() => documents.set(path, { ...documents.get(path), ...resolved(data) })),
        });
        writes.forEach((write) => write());
        return result;
      });
      queue = transaction.catch(() => {});
      return transaction;
    },
  };
  let failDisable = false;
  const auth = {
    async getUser(uid) {
      if (!accounts.has(uid)) throw Object.assign(new Error('Missing'), { code: 'auth/user-not-found' });
      return accounts.get(uid);
    },
    async createUser(fields) {
      const uid = fields.uid ?? `created-${accounts.size}`;
      const record = { ...fields, uid };
      accounts.set(uid, record);
      return record;
    },
    async updateUser(uid, changes) {
      if (changes.disabled && failDisable) throw new Error('Injected disable failure');
      accounts.set(uid, { ...accounts.get(uid), ...changes });
    },
    async deleteUser(uid) { accounts.delete(uid); },
  };
  const service = privilegedAccounts({ auth, db });
  const revision = (uid) => {
    const { seconds, nanoseconds } = documents.get(`users/${uid}`).updatedAt;
    return { seconds, nanoseconds };
  };
  return {
    service, documents, accounts, revision,
    failDisable(value) { failDisable = value; },
    status(caller, uid, action) { return service.changeManagedAccountStatus(caller, { uid, action, revision: revision(uid) }); },
  };
}

test('all four roles are provisioned with a committed profile and no initial password', async () => {
  const { service, accounts, documents } = fixture();
  for (const role of ['ADMIN', 'PROFESSOR', 'STUDENT', 'HIGHSCHOOL_STUDENT']) {
    const { uid } = await service.createPrivilegedAccount('admin', {
      displayName: ' Local name ', email: `${role.toLowerCase()}@example.invalid`, role,
      schoolId: role === 'PROFESSOR' ? 'school-one' : null,
    });
    assert.equal(documents.get(`users/${uid}`).role, role);
    assert.equal(accounts.get(uid).disabled, false);
    assert.equal(accounts.get(uid).password, undefined);
    assert.equal(documents.has(`_managedAccountLifecycle/${uid}`), false);
  }
  await assert.rejects(service.createPrivilegedAccount('admin', {
    displayName: 'Local test', email: 'prof@example.invalid', role: 'PROFESSOR', schoolId: 'missing',
  }), { code: 'invalid-argument' });
  assert.equal([...accounts.values()].some((account) => account.email === 'prof@example.invalid'), false);
});

test('concurrent edits accept one matching revision and reject invalid fields and self-management', async () => {
  const { service, documents, revision, status } = fixture();
  const prior = revision('student');
  const changes = await Promise.allSettled(['New name A', 'New name B'].map((displayName) =>
    service.updateManagedIdentity('admin', { uid: 'student', displayName, revision: prior })));
  assert.equal(changes.filter((result) => result.status === 'fulfilled').length, 1);
  assert.equal(changes.find((result) => result.status === 'rejected').reason.details, 'STALE_PROFILE');
  assert.equal(documents.get('users/student').displayName, 'New name A');
  await assert.rejects(service.updateManagedIdentity('admin', {
    uid: 'student', role: 'PROFESSOR', schoolId: null,
  }), { code: 'invalid-argument' });
  await assert.rejects(service.updateManagedIdentity('admin', {
    uid: 'student', email: 'untrusted@example.invalid',
  }), { code: 'invalid-argument' });
  await assert.rejects(status('student', 'admin', 'BAN'), { code: 'permission-denied' });
  await assert.rejects(status('admin', 'admin', 'BAN'), { code: 'permission-denied' });
});

test('restriction and reactivation are reversible, while removal is permanent and retryable', async () => {
  const { service, documents, accounts, failDisable, status } = fixture();
  await status('admin', 'student', 'BAN');
  assert.equal(documents.get('users/student').status, 'BANNED');
  assert.equal(accounts.get('student').disabled, false);
  await status('admin', 'student', 'REACTIVATE');
  assert.equal(documents.get('users/student').status, 'ACTIVE');
  failDisable(true);
  await assert.rejects(status('admin', 'student', 'DEACTIVATE'), { details: 'AUTH_DISABLE_PENDING' });
  assert.equal(documents.get('users/student').status, 'BANNED');
  assert.equal(documents.get('enrollments/history').studentId, 'student');
  await assert.rejects(status('admin', 'student', 'REACTIVATE'), { details: 'DEACTIVATED' });
  failDisable(false);
  await status('admin', 'student', 'DEACTIVATE');
  assert.equal(accounts.get('student').disabled, true);
  assert.deepEqual(await service.getManagedAccountState('admin', { uid: 'student' }),
    { uid: 'student', lifecycle: 'REMOVED', canSignIn: false });
});

test('two mutual bans serialize against the live administrator profiles', async () => {
  const { documents, status } = fixture();
  const outcome = await Promise.allSettled([
    status('admin', 'other-admin', 'BAN'),
    status('other-admin', 'admin', 'BAN'),
  ]);
  assert.equal(outcome.filter((result) => result.status === 'fulfilled').length, 1);
  assert.equal(outcome.find((result) => result.status === 'rejected').reason.code, 'permission-denied');
  assert.equal([...documents.values()].filter((data) => data.role === 'ADMIN' && data.status === 'ACTIVE').length, 1);
});
