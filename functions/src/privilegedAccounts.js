import { FieldValue, Timestamp } from 'firebase-admin/firestore';
import { HttpsError } from 'firebase-functions/v2/https';

const roles = new Set(['ADMIN', 'PROFESSOR', 'STUDENT', 'HIGHSCHOOL_STUDENT']);
const accountStatuses = new Set(['ACTIVE', 'BANNED']);
const catalogReferences = {
  schools: ['users', 'programs', 'activities', 'questions'].map((collection) => ({ collection, field: 'schoolId' })),
  programs: [{ collection: 'users', field: 'programId' }],
};

export const bootstrapMarkerPath = '_internal/adminBootstrap';

function docId(value, field) {
  if (typeof value !== 'string' || !value || Buffer.byteLength(value) > 1500 ||
      value.includes('/') || value === '.' || value === '..' || /^__.*__$/s.test(value) ||
      value !== value.trim() || /[\u0000-\u001f\u007f]/u.test(value)) {
    throw new HttpsError('invalid-argument', `Invalid ${field}.`);
  }
  return value;
}

function requireFields(data, allowed) {
  if (!data || typeof data !== 'object' || Array.isArray(data) ||
      Object.keys(data).some((field) => !allowed.includes(field))) {
    throw new HttpsError('invalid-argument', 'Invalid account fields.');
  }
}

function requireRole(role, allowed) {
  if (!allowed.has(role)) throw new HttpsError('invalid-argument', 'Invalid role.');
  return role;
}

function schoolAssignment(value, role) {
  if (value === null || value === undefined) {
    if (role === 'PROFESSOR') throw new HttpsError('invalid-argument', 'Professors require a school.');
    return null;
  }
  return docId(value, 'schoolId');
}

function requireAdmin(profile) {
  if (profile?.role !== 'ADMIN' || profile.status !== 'ACTIVE') {
    throw new HttpsError('permission-denied', 'Only an active administrator can perform this operation.');
  }
}

function archivedCatalogEntry(data) {
  return Object.hasOwn(data, 'archivedAt') || Object.hasOwn(data, 'archivedFromUpdatedAt');
}

async function ensureSchool(db, transaction, schoolId, requireActive = false) {
  if (schoolId === null) return;
  const school = await transaction.get(db.collection('schools').doc(schoolId));
  if (!school.exists || (requireActive && archivedCatalogEntry(school.data()))) {
    throw new HttpsError('invalid-argument', 'The selected school does not exist or is archived.');
  }
}

async function requireManagedAdmin(db, transaction, profile) {
  requireAdmin(profile);
  const { displayName, email, createdAt, updatedAt, schoolId, programId, phone, ...identity } = profile;
  if (Object.keys(identity).some((key) => key !== 'role' && key !== 'status') ||
      typeof displayName !== 'string' || !displayName.length || displayName.length > 100 ||
      typeof email !== 'string' || !email.length || email.length > 254 ||
      (phone != null && typeof phone !== 'string') ||
      !(createdAt instanceof Timestamp) || !(updatedAt instanceof Timestamp) || updatedAt < createdAt) {
    throw new HttpsError('permission-denied', 'The administrator profile is malformed.');
  }
  if (schoolId != null) await ensureSchool(db, transaction, docId(schoolId, 'administrator school ID'));
  if (programId != null) {
    const program = await transaction.get(db.collection('programs').doc(docId(programId, 'administrator program ID')));
    const parent = docId(program.get('schoolId'), 'program school ID');
    if (schoolId != null && schoolId !== parent) {
      throw new HttpsError('permission-denied', 'The administrator program assignment is invalid.');
    }
    if (schoolId == null) await ensureSchool(db, transaction, parent);
  }
}

function profileName(value) {
  if (typeof value !== 'string' || !value.trim() || value.trim().length > 100) {
    throw new HttpsError('invalid-argument', 'Invalid display name.');
  }
  return value.trim();
}

function requireRevision(data, current) {
  if (!Object.hasOwn(data, 'revision')) return; // Compatibility with the FB-07 identity callable.
  const revision = data.revision;
  if (!revision || !Number.isSafeInteger(revision.seconds) || !Number.isInteger(revision.nanoseconds) ||
      revision.nanoseconds < 0 || revision.nanoseconds >= 1_000_000_000) {
    throw new HttpsError('invalid-argument', 'Invalid profile revision.');
  }
  if (current.updatedAt?.seconds !== revision.seconds || current.updatedAt?.nanoseconds !== revision.nanoseconds) {
    throw new HttpsError('failed-precondition', 'The profile changed. Reload it.', 'STALE_PROFILE');
  }
}

function requireReadyAccount(lifecycle, allowRemoved = false) {
  if (lifecycle === 'PROVISIONING') {
    throw new HttpsError('failed-precondition', 'Provisioning requires reconciliation.', 'PROVISIONING');
  }
  if (lifecycle === 'REMOVED' && !allowRemoved) {
    throw new HttpsError('failed-precondition', 'The account was permanently deactivated.', 'DEACTIVATED');
  }
}

function profileFor(account, role, schoolId) {
  const profile = {
    displayName: account.displayName || 'Administrator',
    email: account.email,
    role,
    status: 'ACTIVE',
    createdAt: FieldValue.serverTimestamp(),
    updatedAt: FieldValue.serverTimestamp(),
  };
  if (schoolId !== null) profile.schoolId = schoolId;
  return profile;
}

export function privilegedAccounts({ auth, db }) {
  const users = db.collection('users');
  const accountLifecycle = (uid) => db.collection('_managedAccountLifecycle').doc(uid);

  async function requireCaller(callerUid) {
    if (!callerUid) throw new HttpsError('unauthenticated', 'Sign-in is required.');
    const caller = users.doc(docId(callerUid, 'caller UID'));
    requireAdmin((await caller.get()).data());
    const account = await authAccount(callerUid);
    if (!account || account.disabled) throw new HttpsError('permission-denied', 'The caller account is disabled.');
    return caller;
  }

  async function authAccount(uid) {
    try {
      return await auth.getUser(uid);
    } catch (failure) {
      if (failure.code === 'auth/user-not-found') return null;
      throw failure;
    }
  }

  function managedTarget(callerUid, data, fields, editable = true) {
    requireFields(data, ['uid', ...fields]);
    const uid = docId(data.uid, 'target UID');
    if (editable && uid === callerUid) throw new HttpsError('permission-denied', 'Self-edits are not allowed.');
    return users.doc(uid);
  }

  async function targetProfile(transaction, target) {
    const current = (await transaction.get(target)).data();
    if (!current) throw new HttpsError('not-found', 'Target profile does not exist.');
    if (!roles.has(current.role) || !accountStatuses.has(current.status)) {
      throw new HttpsError('failed-precondition', 'Target profile has invalid role or status.');
    }
    return current;
  }

  return {
    async deleteCatalogEntry(callerUid, data) {
      const caller = await requireCaller(callerUid);
      requireFields(data, ['collection', 'id']);
      const { collection, id } = data;
      if (collection !== 'schools' && collection !== 'programs') {
        throw new HttpsError('invalid-argument', 'Select schools or programs.');
      }
      const target = db.collection(collection).doc(docId(id, 'catalog ID'));
      await db.runTransaction(async (transaction) => {
        await requireManagedAdmin(db, transaction, (await transaction.get(caller)).data());
        const entry = await transaction.get(target);
        if (!entry.exists) throw new HttpsError('not-found', 'The catalog entry does not exist.');
        if (archivedCatalogEntry(entry.data())) {
          throw new HttpsError('failed-precondition', 'Archived catalog entries must be retained.');
        }
        for (const reference of catalogReferences[collection]) {
          const query = db.collection(reference.collection).where(reference.field, '==', id).limit(1);
          if (!(await transaction.get(query)).empty) {
            throw new HttpsError('failed-precondition', 'The catalog entry is still referenced.');
          }
        }
        transaction.delete(target);
      });
      return { id };
    },

    async bootstrapAdmin(uid) {
      const target = users.doc(docId(uid, 'Auth UID'));
      const account = await auth.getUser(uid);
      if (account.disabled || !account.email || !account.emailVerified) {
        throw new HttpsError('failed-precondition', 'Select an enabled Auth account with a verified email.');
      }

      const marker = db.doc(bootstrapMarkerPath);
      await db.runTransaction(async (transaction) => {
        if ((await transaction.get(marker)).exists) {
          throw new HttpsError('already-exists', 'Administrator bootstrap has already completed.');
        }
        const admins = await transaction.get(users.where('role', '==', 'ADMIN').limit(1));
        if (!admins.empty || (await transaction.get(target)).exists) {
          throw new HttpsError('already-exists', 'An administrator or target profile already exists.');
        }
        transaction.create(target, profileFor(account, 'ADMIN', null));
        transaction.create(marker, { uid, createdAt: FieldValue.serverTimestamp() });
      });
      return { uid };
    },

    async createPrivilegedAccount(callerUid, data, { uid } = {}) {
      const caller = await requireCaller(callerUid);
      requireFields(data, ['email', 'displayName', 'role', 'schoolId']);
      const email = typeof data.email === 'string' ? data.email.trim() : '';
      const displayName = profileName(data.displayName);
      if (email.length > 254 || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/u.test(email)) {
        throw new HttpsError('invalid-argument', 'Invalid email.');
      }
      const role = requireRole(data.role, roles);
      const schoolId = schoolAssignment(data.schoolId, role);

      // Only trusted in-process callers can select a UID. Callable data has its own allowlist.
      const identity = uid === undefined ? {} : { uid: docId(uid, 'Auth UID') };
      let account;
      try {
        account = await auth.createUser({ ...identity, email, displayName, disabled: true });
      } catch (failure) {
        if (failure.code === 'auth/email-already-exists') {
          throw new HttpsError('already-exists', 'An Auth account already exists for this address.');
        }
        if (failure.code === 'auth/invalid-email') {
          throw new HttpsError('invalid-argument', 'Invalid email.');
        }
        throw new HttpsError('internal', 'Could not create the disabled Auth account.');
      }

      try {
        await db.runTransaction(async (transaction) => {
          await requireManagedAdmin(db, transaction, (await transaction.get(caller)).data());
          await ensureSchool(db, transaction, schoolId, true);
          transaction.create(users.doc(account.uid), profileFor(account, role, schoolId));
          transaction.create(accountLifecycle(account.uid), { state: 'PROVISIONING', updatedAt: FieldValue.serverTimestamp() });
        });
      } catch (failure) {
        if (failure instanceof HttpsError) {
          try {
            await auth.deleteUser(account.uid);
          } catch {
            throw new HttpsError('internal', 'Provisioning was denied and the new account remains disabled.');
          }
          throw failure;
        }
        throw new HttpsError('internal', 'Profile commit could not be confirmed; the new account remains disabled.');
      }

      try {
        await auth.updateUser(account.uid, { disabled: false });
        await accountLifecycle(account.uid).delete();
      } catch {
        throw new HttpsError('internal', 'Auth activation could not be confirmed; reconcile the committed profile.');
      }
      return { uid: account.uid };
    },

    async getManagedAccountState(callerUid, data) {
      const caller = await requireCaller(callerUid);
      const target = managedTarget(callerUid, data, [], false);
      const lifecycle = await db.runTransaction(async (transaction) => {
        await requireManagedAdmin(db, transaction, (await transaction.get(caller)).data());
        await targetProfile(transaction, target);
        return (await transaction.get(accountLifecycle(target.id))).get('state') ?? null;
      });
      const account = await authAccount(target.id);
      return { uid: target.id, lifecycle, canSignIn: account !== null && !account.disabled };
    },

    async updateManagedIdentity(callerUid, data) {
      const caller = await requireCaller(callerUid);
      const editable = ['role', 'schoolId', 'displayName', 'phone'];
      const target = managedTarget(callerUid, data, [...editable, 'revision']);
      if (!editable.some((key) => Object.hasOwn(data, key))) {
        throw new HttpsError('invalid-argument', 'No profile fields supplied.');
      }
      if (Object.hasOwn(data, 'role')) requireRole(data.role, roles);
      const name = Object.hasOwn(data, 'displayName') ? profileName(data.displayName) : undefined;
      const phone = typeof data.phone === 'string' ? data.phone.trim() : data.phone;
      if (Object.hasOwn(data, 'phone') && phone !== null && (typeof phone !== 'string' || phone.length > 40)) {
        throw new HttpsError('invalid-argument', 'Invalid phone number.');
      }

      await db.runTransaction(async (transaction) => {
        await requireManagedAdmin(db, transaction, (await transaction.get(caller)).data());
        const current = await targetProfile(transaction, target);
        if (current.deactivatedAt != null) {
          throw new HttpsError('failed-precondition', 'Application access was permanently deactivated.', 'DEACTIVATED');
        }
        requireRevision(data, current);
        requireReadyAccount((await transaction.get(accountLifecycle(target.id))).get('state'));
        const role = data.role ?? current.role;
        const schoolId = schoolAssignment(Object.hasOwn(data, 'schoolId') ? data.schoolId : current.schoolId, role);
        await ensureSchool(db, transaction, schoolId, schoolId !== (current.schoolId ?? null));
        if (current.programId != null) {
          const program = await transaction.get(db.collection('programs').doc(docId(current.programId, 'programId')));
          if (!program.exists || (schoolId != null && program.get('schoolId') !== schoolId)) {
            throw new HttpsError('failed-precondition', 'The assigned program must belong to the selected school.', 'PROGRAM_SCHOOL');
          }
          if (schoolId == null) await ensureSchool(db, transaction, docId(program.get('schoolId'), 'program school'));
        }
        const changes = {};
        if (role !== current.role) changes.role = role;
        if (schoolId !== (current.schoolId ?? null)) changes.schoolId = schoolId ?? FieldValue.delete();
        if (name !== undefined && name !== current.displayName) changes.displayName = name;
        if (phone !== undefined && (phone || null) !== (current.phone ?? null)) changes.phone = phone || FieldValue.delete();
        if (Object.keys(changes).length) {
          transaction.update(target, { ...changes, updatedAt: FieldValue.serverTimestamp() });
        }
      });
      return { uid: target.id };
    },

    async changeManagedAccountStatus(callerUid, data) {
      const caller = await requireCaller(callerUid);
      const target = managedTarget(callerUid, data, ['action', 'revision']);
      if (!['BAN', 'REACTIVATE', 'DEACTIVATE'].includes(data.action) || !Object.hasOwn(data, 'revision')) {
        throw new HttpsError('invalid-argument', 'Invalid account status action.');
      }
      const deactivating = data.action === 'DEACTIVATE';
      const reactivating = data.action === 'REACTIVATE';
      if (reactivating) {
        const account = await authAccount(target.id);
        if (!account || account.disabled) {
          throw new HttpsError('failed-precondition', 'The Auth account is unavailable.', 'AUTH_DISABLED');
        }
      }
      const marker = accountLifecycle(target.id);
      await db.runTransaction(async (transaction) => {
        // Reading the active, distinct caller in the same transaction protects the last active admin,
        // including when two admins attempt to demote or deactivate each other concurrently.
        await requireManagedAdmin(db, transaction, (await transaction.get(caller)).data());
        const current = await targetProfile(transaction, target);
        if (current.deactivatedAt != null) {
          throw new HttpsError('failed-precondition', 'Application access was permanently deactivated.', 'DEACTIVATED');
        }
        requireRevision(data, current);
        const lifecycle = (await transaction.get(marker)).get('state');
        requireReadyAccount(lifecycle, deactivating);
        if (reactivating) {
          const schoolId = schoolAssignment(current.schoolId, current.role);
          await ensureSchool(db, transaction, schoolId);
          if (current.programId != null) {
            const program = await transaction.get(db.collection('programs').doc(docId(current.programId, 'programId')));
            const parent = program.get('schoolId');
            if (schoolId == null) await ensureSchool(db, transaction, docId(parent, 'program school'));
            else if (parent !== schoolId) {
              throw new HttpsError('failed-precondition', 'Invalid program school assignment.', 'PROGRAM_SCHOOL');
            }
          }
        }
        const status = reactivating ? 'ACTIVE' : 'BANNED';
        if (current.status !== status || (deactivating && lifecycle !== 'REMOVED')) {
          transaction.update(target, { status, updatedAt: FieldValue.serverTimestamp() });
        }
        if (deactivating && lifecycle !== 'REMOVED') {
          transaction.create(marker, { state: 'REMOVED', updatedAt: FieldValue.serverTimestamp() });
        }
      });

      if (deactivating) {
        // Firestore already denies protected access. The permanent marker prevents a competing enable.
        try {
          if (await authAccount(target.id)) await auth.updateUser(target.id, { disabled: true });
        } catch (failure) {
          if (failure.code !== 'auth/user-not-found') {
            throw new HttpsError('unavailable', 'App access is blocked. Retry Auth deactivation.', 'AUTH_DISABLE_PENDING');
          }
        }
      }
      return { uid: target.id };
    },
  };
}
