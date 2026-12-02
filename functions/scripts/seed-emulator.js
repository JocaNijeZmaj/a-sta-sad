import { isDeepStrictEqual } from 'node:util';
import { pathToFileURL } from 'node:url';
import { FieldValue, Timestamp } from 'firebase-admin/firestore';
import { localAdminSdk } from '../src/adminSdk.js';
import { bootstrapMarkerPath, privilegedAccounts } from '../src/privilegedAccounts.js';
import { firstAdminUid, fixtures, seedMarkerPath } from './emulator-fixtures.js';

const seedVersion = 1;
const seedProjects = new Set(['a-sta-sad-dev', 'demo-asta-sad-fb05', 'demo-asta-sad-fb13']);

function seedContext(projectId, password) {
  if (!seedProjects.has(projectId)) throw new Error('Select an FB-05 emulator project ID.');
  const services = localAdminSdk(projectId);
  if (typeof password !== 'string' || password.length < 12) {
    throw new Error('Set FB05_EMULATOR_PASSWORD to a disposable password of at least 12 characters.');
  }
  return services;
}

function profileFields({ email, displayName, role, schoolId }) {
  return { email, displayName, role, status: 'ACTIVE', ...(schoolId ? { schoolId } : {}) };
}

function checkProfile(snapshot, user) {
  const data = snapshot.data();
  const { createdAt, updatedAt, ...fields } = data ?? {};
  if (!(createdAt instanceof Timestamp) || !(updatedAt instanceof Timestamp) ||
      updatedAt.toMillis() < createdAt.toMillis() || !isDeepStrictEqual(fields, profileFields(user))) {
    throw new Error(`Seed profile is missing or differs from the fixture at ${snapshot.ref.path}.`);
  }
}

function checkDocument(snapshot, row) {
  if (!isDeepStrictEqual(snapshot.data(), row.fields)) {
    throw new Error(`Seed document is missing or differs from the fixture at ${row.path}.`);
  }
}

async function readAccounts(auth, users) {
  const { users: accounts } = await auth.getUsers(users.flatMap(({ uid, email }) => [{ uid }, { email }]));
  return new Map(accounts.map((account) => [account.uid, account]));
}

function checkIdentity(user, accounts) {
  const account = accounts.get(user.uid);
  const emailOwner = [...accounts.values()].find(({ email }) => email === user.email);
  if ((account && (account.email !== user.email || account.displayName !== user.displayName)) ||
      (emailOwner && emailOwner.uid !== user.uid)) {
    throw new Error(`Conflicting Auth identity for ${user.uid}.`);
  }
  return account;
}

async function claimNamespace(db, data, accounts) {
  const manifest = db.doc(seedMarkerPath);
  const marker = db.doc(bootstrapMarkerPath);
  return db.runTransaction(async (transaction) => {
    const [reservation, bootstrap] = await transaction.getAll(manifest, marker);
    if (bootstrap.exists && bootstrap.get('uid') !== firstAdminUid) {
      throw new Error('This emulator already has a different bootstrap administrator. Use a fresh emulator for FB-05.');
    }
    if (reservation.exists) {
      if (reservation.get('version') !== seedVersion || typeof reservation.get('complete') !== 'boolean') {
        throw new Error('The FB-05 fixture reservation is incompatible.');
      }
      return reservation.get('complete');
    }
    if (bootstrap.exists || accounts.size) {
      throw new Error('An Auth identity or bootstrap marker already occupies the unclaimed FB-05 namespace.');
    }
    const reserved = [
      ...data.users.map(({ uid }) => db.doc(`users/${uid}`)),
      ...[...data.catalog, ...data.content].map(({ path }) => db.doc(path)),
    ];
    const existing = (await transaction.getAll(...reserved)).find((snapshot) => snapshot.exists);
    if (existing) throw new Error(`Unrelated document occupies the FB-05 namespace at ${existing.ref.path}.`);
    const admins = await transaction.get(db.collection('users').where('role', '==', 'ADMIN').limit(1));
    if (!admins.empty) throw new Error('An administrator already exists. Use a fresh emulator for FB-05.');
    transaction.create(manifest, { version: seedVersion, complete: false });
    return false;
  });
}

async function createDocuments(db, rows) {
  await db.runTransaction(async (transaction) => {
    const snapshots = await transaction.getAll(...rows.map(({ path }) => db.doc(path)));
    for (const [index, snapshot] of snapshots.entries()) {
      const row = rows[index];
      if (snapshot.exists) checkDocument(snapshot, row);
      else transaction.create(snapshot.ref, row.fields);
    }
  });
}

async function provisionUser({ auth, db }, service, user, account, password) {
  const { uid, email, displayName, role, schoolId } = user;
  const profile = db.doc(`users/${uid}`);
  const existing = await profile.get();
  if (existing.exists) {
    checkProfile(existing, user);
    if (!account || account.disabled) throw new Error(`Reconcile the missing or disabled Auth account for ${uid} locally.`);
  } else if (uid === firstAdminUid) {
    if (!account) await auth.createUser({ uid, email, displayName, emailVerified: true });
    await service.bootstrapAdmin(uid);
  } else if (role === 'HIGHSCHOOL_STUDENT') {
    if (account && !account.disabled) throw new Error(`The orphaned Auth account for ${uid} is enabled.`);
    if (!account) await auth.createUser({ uid, email, displayName, disabled: true });
    await profile.create({
      ...profileFields(user), createdAt: FieldValue.serverTimestamp(), updatedAt: FieldValue.serverTimestamp(),
    });
    await auth.updateUser(uid, { password, disabled: false });
    return;
  } else {
    if (account) throw new Error(`Reconcile the orphaned fixture Auth account for ${uid} locally.`);
    await service.createPrivilegedAccount(firstAdminUid, {
      email, displayName, role, ...(schoolId ? { schoolId } : {}),
    }, { uid });
  }
  await auth.updateUser(uid, { password });
}

async function signIn(user, password) {
  const response = await fetch(
    'http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=emulator',
    {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email: user.email, password, returnSecureToken: true }),
      signal: AbortSignal.timeout(10_000),
      redirect: 'error',
    },
  );
  if (!response.ok || (await response.json()).localId !== user.uid) {
    throw new Error(`Auth emulator sign-in failed for ${user.uid}. Use the password from the original seed.`);
  }
}

async function verify({ auth, db }, data, password, requireComplete) {
  const [bootstrap, reservation] = await db.getAll(db.doc(bootstrapMarkerPath), db.doc(seedMarkerPath));
  if (bootstrap.get('uid') !== firstAdminUid || reservation.get('version') !== seedVersion ||
      (requireComplete && reservation.get('complete') !== true)) {
    throw new Error('The FB-05 seed has not completed its bootstrap and fixture reservation.');
  }
  const accounts = await readAccounts(auth, data.users);
  const profiles = await db.getAll(...data.users.map(({ uid }) => db.doc(`users/${uid}`)));
  const rows = [...data.catalog, ...data.content];
  const snapshots = await db.getAll(...rows.map(({ path }) => db.doc(path)));
  for (const [index, user] of data.users.entries()) {
    checkProfile(profiles[index], user);
    const account = checkIdentity(user, accounts);
    if (!account || account.disabled || (user.uid === firstAdminUid && !account.emailVerified)) {
      throw new Error(`The fixture Auth account for ${user.uid} is missing or invalid.`);
    }
  }
  snapshots.forEach((snapshot, index) => checkDocument(snapshot, rows[index]));
  for (let start = 0; start < data.users.length; start += 5) {
    await Promise.all(data.users.slice(start, start + 5).map((user) => signIn(user, password)));
  }
  return { users: data.users.length, documents: rows.length };
}

export async function seedEmulator({ projectId, bootstrapUid, password }) {
  const services = seedContext(projectId, password);
  if (bootstrapUid !== firstAdminUid) throw new Error(`Explicitly select ${firstAdminUid} as the bootstrap UID.`);
  const { auth, db } = services;
  const data = fixtures();
  const accounts = await readAccounts(auth, data.users);
  const complete = await claimNamespace(db, data, accounts);
  if (complete) return verify(services, data, password, true);

  const service = privilegedAccounts(services);
  await createDocuments(db, data.catalog);
  for (const user of data.users) {
    await provisionUser(services, service, user, checkIdentity(user, accounts), password);
  }
  await createDocuments(db, data.content);
  const result = await verify(services, data, password, false);
  await db.doc(seedMarkerPath).update({ complete: true });
  return result;
}

export async function verifyEmulator({ projectId, password }) {
  return verify(seedContext(projectId, password), fixtures(), password, true);
}

async function main() {
  const args = process.argv.slice(2);
  const option = (name) => args.includes(name) ? args[args.indexOf(name) + 1] : undefined;
  const password = process.env.FB05_EMULATOR_PASSWORD;
  const options = { projectId: option('--project'), bootstrapUid: option('--bootstrap-uid'), password };
  const result = args.includes('--verify') ? await verifyEmulator(options) : await seedEmulator(options);
  console.log(`Verified ${result.users} Auth sign-ins and profiles, plus ${result.documents} fixture documents.`);
  if (args.includes('--hold')) {
    console.log('Seeded emulators are ready. Press Ctrl+C to stop them.');
    setInterval(() => {}, 2_147_483_647);
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main().catch((error) => {
    const password = process.env.FB05_EMULATOR_PASSWORD;
    console.error(password ? error.message.replaceAll(password, '[redacted]') : error.message);
    process.exitCode = 1;
  });
}
