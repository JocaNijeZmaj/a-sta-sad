import { FieldValue, Timestamp } from 'firebase-admin/firestore';
import { HttpsError } from 'firebase-functions/v2/https';

const privilegedRoles = new Set(['ADMIN', 'PROFESSOR', 'STUDENT']);
const roles = new Set([...privilegedRoles, 'HIGHSCHOOL_STUDENT']);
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

async function ensureSchool(db, transaction, schoolId) {
  if (schoolId !== null && !(await transaction.get(db.collection('schools').doc(schoolId))).exists) {
    throw new HttpsError('invalid-argument', 'The selected school does not exist.');
  }
}

async function requireCatalogAdmin(db, transaction, profile) {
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

  async function requireCaller(callerUid) {
    if (!callerUid) throw new HttpsError('unauthenticated', 'Sign-in is required.');
    const caller = users.doc(docId(callerUid, 'caller UID'));
    requireAdmin((await caller.get()).data());
    const account = await auth.getUser(callerUid);
    if (account.disabled) throw new HttpsError('permission-denied', 'The caller account is disabled.');
    return caller;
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
        await requireCatalogAdmin(db, transaction, (await transaction.get(caller)).data());
        if (!(await transaction.get(target)).exists) {
          throw new HttpsError('not-found', 'The catalog entry does not exist.');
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
      const displayName = typeof data.displayName === 'string' ? data.displayName.trim() : '';
      if (!email || email.length > 254 || !displayName || displayName.length > 100) {
        throw new HttpsError('invalid-argument', 'An email and display name are required.');
      }
      const role = requireRole(data.role, privilegedRoles);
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
          requireAdmin((await transaction.get(caller)).data());
          await ensureSchool(db, transaction, schoolId);
          transaction.create(users.doc(account.uid), profileFor(account, role, schoolId));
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
      } catch {
        throw new HttpsError('internal', 'Auth activation could not be confirmed; reconcile the committed profile.');
      }
      return { uid: account.uid };
    },

    async updateManagedIdentity(callerUid, data) {
      const caller = await requireCaller(callerUid);
      requireFields(data, ['uid', 'role', 'schoolId']);
      const targetUid = docId(data.uid, 'target UID');
      if (targetUid === callerUid) throw new HttpsError('permission-denied', 'Self-edits are not allowed.');

      const hasRole = Object.hasOwn(data, 'role');
      const hasSchool = Object.hasOwn(data, 'schoolId');
      if (!hasRole && !hasSchool) throw new HttpsError('invalid-argument', 'No identity fields supplied.');
      if (hasRole) requireRole(data.role, roles);
      const target = users.doc(targetUid);

      await db.runTransaction(async (transaction) => {
        requireAdmin((await transaction.get(caller)).data());
        const current = (await transaction.get(target)).data();
        if (!current) throw new HttpsError('not-found', 'Target profile does not exist.');
        if (!roles.has(current.role) || !accountStatuses.has(current.status)) {
          throw new HttpsError('failed-precondition', 'Target profile has invalid role or status.');
        }

        const role = hasRole ? data.role : current.role;
        const schoolId = schoolAssignment(hasSchool ? data.schoolId : current.schoolId, role);
        await ensureSchool(db, transaction, schoolId);
        if (current.programId !== undefined && current.programId !== null) {
          const program = await transaction.get(db.collection('programs').doc(docId(current.programId, 'programId')));
          if (!program.exists || program.data().schoolId !== schoolId) {
            throw new HttpsError('failed-precondition', 'The assigned program must belong to the selected school.');
          }
        }

        const changes = {};
        if (role !== current.role) changes.role = role;
        if (schoolId !== (current.schoolId ?? null)) changes.schoolId = schoolId ?? FieldValue.delete();
        if (Object.keys(changes).length) {
          transaction.update(target, { ...changes, updatedAt: FieldValue.serverTimestamp() });
        }
      });
      return { uid: targetUid };
    },
  };
}
