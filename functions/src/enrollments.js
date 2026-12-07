import { FieldPath, FieldValue, Timestamp } from 'firebase-admin/firestore';
import { HttpsError } from 'firebase-functions/v2/https';
import { isDocumentId, pairId } from './pairId.js';

const participantRoles = new Set(['STUDENT', 'HIGHSCHOOL_STUDENT']);
const managerRoles = new Set(['ADMIN', 'PROFESSOR']);
const profileFields = new Set([
  'displayName', 'email', 'role', 'status', 'createdAt', 'updatedAt', 'schoolId', 'programId', 'phone',
]);
const activityStatuses = new Set(['PUBLISHED', 'CANCELLED', 'REMOVED']);
const enrollmentStatuses = new Set(['ACTIVE', 'CANCELLED', 'COMPLETED']);
const GRPC_ABORTED = 10;
const optionalNote = (value) => value == null || typeof value === 'string';

function invalidState(message, details) {
  throw new HttpsError('failed-precondition', message, details);
}

function requestFor(uid, data, action) {
  if (!uid) throw new HttpsError('unauthenticated', 'Sign-in is required.');
  const fields = action === 'cancel' ? ['activityId', 'revision', 'reason']
    : (action === 'complete' ? ['activityId', 'revision'] : ['activityId']);
  if (!data || typeof data !== 'object' || Array.isArray(data) ||
      fields.some((field) => !Object.hasOwn(data, field)) ||
      Object.keys(data).some((field) => !fields.includes(field) && !(action === 'complete' && field === 'note'))) {
    throw new HttpsError('invalid-argument', 'Invalid enrollment request fields.');
  }
  const id = pairId(data.activityId, uid);
  if (action === 'enroll' || action === 'read') return { id, activityId: data.activityId };
  const input = action === 'cancel' ? data.reason : data.note;
  const note = typeof input === 'string' ? input.trim() : '';
  if (!optionalNote(input) || (action === 'cancel' && !note) || note.length > 1000) {
    throw new HttpsError('invalid-argument', 'Invalid cancellation reason or completion note.', 'INVALID_NOTE');
  }
  return { id, activityId: data.activityId, note, revision: parseTimestamp(data.revision) };
}

export function parseTimestamp(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value) || Object.keys(value).length !== 2 ||
      !Object.hasOwn(value, 'seconds') || !Object.hasOwn(value, 'nanoseconds') ||
      !Number.isSafeInteger(value.seconds) || value.seconds < -62135596800 || value.seconds > 253402300799 ||
      !Number.isInteger(value.nanoseconds) || value.nanoseconds < 0 || value.nanoseconds >= 1_000_000_000) {
    throw new HttpsError('invalid-argument', 'Invalid timestamp.');
  }
  return new Timestamp(value.seconds, value.nanoseconds);
}

function validAudit(data) {
  return data.createdAt instanceof Timestamp && data.updatedAt instanceof Timestamp && data.createdAt <= data.updatedAt;
}

export async function requireActiveProfile(db, transaction, profile, roles, detail) {
  function deny() {
    throw new HttpsError('permission-denied', 'The current profile is not eligible.', detail);
  }

  if (!profile || profile.status !== 'ACTIVE' || !roles.has(profile.role) ||
      Object.keys(profile).some((field) => !profileFields.has(field)) ||
      typeof profile.displayName !== 'string' || !profile.displayName.length || profile.displayName.length > 100 ||
      typeof profile.email !== 'string' || !profile.email.length || profile.email.length > 254 ||
      (profile.phone != null && typeof profile.phone !== 'string') || !validAudit(profile) ||
      (profile.schoolId != null && !isDocumentId(profile.schoolId)) ||
      (profile.role === 'PROFESSOR' && !isDocumentId(profile.schoolId)) ||
      (profile.programId != null && !isDocumentId(profile.programId))) deny();

  let schoolId = profile.schoolId;
  if (profile.programId != null) {
    const program = await transaction.get(db.collection('programs').doc(profile.programId));
    const parent = program.data()?.schoolId;
    if (!isDocumentId(parent) || (schoolId != null && schoolId !== parent)) deny();
    schoolId = parent;
  }
  if (schoolId != null && !(await transaction.get(db.collection('schools').doc(schoolId))).exists) deny();
}

const requireParticipant = (db, transaction, profile, detail) =>
  requireActiveProfile(db, transaction, profile, participantRoles, detail);

export function requireScope(profile, activity) {
  if (profile.role === 'PROFESSOR' && (!activity || activity.schoolId !== profile.schoolId)) {
    throw new HttpsError('permission-denied', 'The activity is outside the assigned school.');
  }
  requireActivity(activity);
  if (!isDocumentId(activity.schoolId)) invalidState('The activity school is invalid.', 'INVALID_ACTIVITY');
}

function requireActivity(activity) {
  if (!activity) throw new HttpsError('not-found', 'The activity does not exist.', 'ACTIVITY_MISSING');
  const { capacity, reservedSeatCount, status, startsAt, endsAt } = activity;
  if (!activityStatuses.has(status) || !(startsAt instanceof Timestamp) || !(endsAt instanceof Timestamp) ||
      startsAt >= endsAt || !validAudit(activity) ||
      !Number.isInteger(capacity) || capacity <= 0 || capacity > 2147483647 ||
      !Number.isInteger(reservedSeatCount) || reservedSeatCount < 0 || reservedSeatCount > capacity) {
    invalidState('The activity schedule or capacity data is invalid.', 'INVALID_ACTIVITY');
  }
}

function requireEnrollment(enrollment, activityId, uid, reserved) {
  if (!enrollment) return;
  if (enrollment.activityId !== activityId || enrollment.studentId !== uid ||
      !enrollmentStatuses.has(enrollment.status) || !validAudit(enrollment) ||
      !optionalNote(enrollment.cancellationReason) || !optionalNote(enrollment.completionNote) ||
      (enrollment.status !== 'CANCELLED' && reserved === 0)) {
    invalidState('The stored enrollment or its reservation count is invalid.', 'INVALID_ENROLLMENT');
  }
}

function enrollmentResult(id, enrollment, activityId, uid) {
  requireEnrollment(enrollment, activityId, uid);
  const timestamp = ({ seconds, nanoseconds }) => ({ seconds, nanoseconds });
  return {
    id, activityId, studentId: uid, status: enrollment.status,
    createdAt: timestamp(enrollment.createdAt),
    updatedAt: timestamp(enrollment.updatedAt),
    cancellationReason: enrollment.cancellationReason ?? null,
    completionNote: enrollment.completionNote ?? null,
  };
}

function transition(action, request, activity, current, now) {
  if (action === 'enroll') {
    if (current?.status === 'ACTIVE') {
      throw new HttpsError('already-exists', 'An active enrollment already exists.', 'ALREADY_ENROLLED');
    }
    if (current?.status === 'COMPLETED') invalidState('The enrollment is already completed.', 'ENROLLMENT_CLOSED');
    if (activity.status !== 'PUBLISHED') invalidState('The activity is not published.', 'ACTIVITY_UNPUBLISHED');
    if (activity.startsAt <= now) invalidState('The enrollment window has closed.', 'ACTIVITY_STARTED');
    if (activity.reservedSeatCount === activity.capacity) {
      throw new HttpsError('resource-exhausted', 'The activity has no free seats.', 'ACTIVITY_FULL');
    }
    return { status: 'ACTIVE', seats: 1 };
  }

  if (!current) throw new HttpsError('not-found', 'The caller has no enrollment.', 'ENROLLMENT_MISSING');
  const status = action === 'cancel' ? 'CANCELLED' : 'COMPLETED';
  if (current.status === status) return { status, unchanged: true };
  if (current.status !== 'ACTIVE') invalidState('The enrollment is not active.', 'ENROLLMENT_CLOSED');
  if (!current.updatedAt.isEqual(request.revision)) invalidState('The enrollment revision changed.', 'STALE_ENROLLMENT');

  if (action === 'complete') {
    if (activity.status !== 'PUBLISHED') invalidState('The activity is not published.', 'ACTIVITY_UNPUBLISHED');
    if (activity.endsAt > now) invalidState('The activity has not ended.', 'ACTIVITY_ONGOING');
    return { status, seats: 0, note: { completionNote: request.note || FieldValue.delete() } };
  }
  return { status, seats: -1, note: { cancellationReason: request.note } };
}

function onlyFields(data, required, optional = []) {
  if (!data || typeof data !== 'object' || Array.isArray(data) ||
      required.some((key) => !Object.hasOwn(data, key)) ||
      Object.keys(data).some((key) => !required.includes(key) && !optional.includes(key))) {
    throw new HttpsError('invalid-argument', 'Invalid roster request fields.');
  }
}

function rosterRequest(uid, data, required, optional = []) {
  if (!uid) throw new HttpsError('unauthenticated', 'Sign-in is required.');
  onlyFields(data, ['activityId', ...required], optional);
  if (!isDocumentId(uid) || !isDocumentId(data.activityId)) throw new HttpsError('invalid-argument', 'Invalid document ID.');
}

export function authorizeActivityManager(db, transaction, profile, detail) {
  return requireActiveProfile(db, transaction, profile, managerRoles, detail);
}

export function enrollmentOperations(db, { now = Timestamp.now } = {}) {
  const users = db.collection('users');
  const activities = db.collection('activities');
  const enrollments = db.collection('enrollments');
  const authorizeManager = (transaction, profile) =>
    authorizeActivityManager(db, transaction, profile, 'ROSTER_ACCESS');

  async function run(uid, data, action, managed = false) {
    let studentId = uid;
    let payload = data;
    if (managed) {
      const removing = action === 'cancel';
      rosterRequest(uid, data, removing ? ['studentId', 'revision'] : ['studentId']);
      if (!isDocumentId(data.studentId)) throw new HttpsError('invalid-argument', 'Invalid participant UID.');
      studentId = data.studentId;
      payload = removing
        ? { activityId: data.activityId, revision: data.revision, reason: 'Prijavu je otkazao organizator aktivnosti.' }
        : { activityId: data.activityId };
    }
    const request = requestFor(studentId, payload, action);
    const profileRef = users.doc(uid);
    const activityRef = activities.doc(request.activityId);
    const enrollmentRef = enrollments.doc(request.id);

    return db.runTransaction(async (transaction) => {
      const profile = await transaction.get(profileRef);
      if (managed) await authorizeManager(transaction, profile.data());
      else await requireParticipant(db, transaction, profile.data());
      const [activityDoc, enrollmentDoc] = await transaction.getAll(activityRef, enrollmentRef);
      const activity = activityDoc.data();
      const current = enrollmentDoc.data();
      let participantProfile = profile.data();
      if (managed) {
        requireScope(profile.data(), activity);
        if (action === 'enroll') {
          participantProfile = (await transaction.get(users.doc(studentId))).data();
          await requireParticipant(db, transaction, participantProfile, 'INELIGIBLE_PARTICIPANT');
        }
      } else requireActivity(activity);
      requireEnrollment(current, request.activityId, studentId, activity.reservedSeatCount);

      // Read the trusted clock on each attempt, after reading state protected by this transaction.
      const { status, seats, note, unchanged } = transition(action, request, activity, current, now());
      const outcome = { enrollmentId: request.id, activityId: request.activityId, status, changed: !unchanged };
      if (unchanged) return outcome;

      const updatedAt = FieldValue.serverTimestamp();
      if (!current) {
        transaction.create(enrollmentRef, {
          activityId: request.activityId, studentId, status, createdAt: updatedAt, updatedAt,
          participantDisplayName: participantProfile.displayName,
        });
      } else {
        const patch = action === 'enroll'
          ? { cancellationReason: FieldValue.delete(), completionNote: FieldValue.delete(),
              cancelledFromUpdatedAt: FieldValue.delete(), participantDisplayName: participantProfile.displayName }
          : note;
        transaction.update(enrollmentRef, { ...patch, status, updatedAt });
      }
      if (seats !== 0) {
        transaction.update(activityRef, { reservedSeatCount: activity.reservedSeatCount + seats, updatedAt });
      }
      return outcome;
    }).catch((failure) => {
      if (failure.code === GRPC_ABORTED) {
        throw new HttpsError('aborted', 'The enrollment changed while saving. Reload and try again.', 'TRANSACTION_CONFLICT');
      }
      throw failure;
    });
  }

  async function readOwn(uid, data) {
    const { id, activityId } = requestFor(uid, data, 'read');
    return db.runTransaction(async (transaction) => {
      await requireParticipant(db, transaction, (await transaction.get(db.collection('users').doc(uid))).data());
      const document = await transaction.get(db.collection('enrollments').doc(id));
      const enrollment = document.data();
      return { enrollment: enrollment ? enrollmentResult(id, enrollment, activityId, uid) : null };
    });
  }

  async function listOwn(uid, data) {
    if (!uid) throw new HttpsError('unauthenticated', 'Sign-in is required.');
    if (!isDocumentId(uid) || !data || typeof data !== 'object' || Array.isArray(data) ||
        Object.keys(data).some((key) => key !== 'after')) {
      throw new HttpsError('invalid-argument', 'Invalid enrollment list request.');
    }
    const after = data.after;
    let afterTime;
    if (Object.hasOwn(data, 'after')) {
      if (!after || !isDocumentId(after.id) || Object.keys(after).length !== 2 ||
          !after.id.startsWith('v1.') || !after.id.endsWith(`.${Buffer.from(uid).toString('base64url')}`)) {
        throw new HttpsError('invalid-argument', 'Invalid enrollment cursor.');
      }
      afterTime = parseTimestamp(after.updatedAt);
    }
    const pageSize = 25;
    return db.runTransaction(async (transaction) => {
      await requireParticipant(db, transaction, (await transaction.get(db.collection('users').doc(uid))).data());
      const query = db.collection('enrollments').where('studentId', '==', uid)
        .orderBy('updatedAt', 'desc').orderBy(FieldPath.documentId(), 'desc');
      const page = afterTime === undefined ? query : query.startAfter(afterTime, after.id);
      const result = await transaction.get(page.limit(pageSize + 1));
      return {
        hasMore: result.docs.length > pageSize,
        enrollments: result.docs.slice(0, pageSize).map((document) => {
          const enrollment = document.data();
          if (!isDocumentId(enrollment.activityId) || document.id !== pairId(enrollment.activityId, uid)) {
            invalidState('The stored enrollment ID is invalid.', 'INVALID_ENROLLMENT');
          }
          return enrollmentResult(document.id, enrollment, enrollment.activityId, uid);
        }),
      };
    });
  }

  function rosterTransaction(uid, activityId, operation) {
    return db.runTransaction(async (transaction) => {
      const profile = (await transaction.get(users.doc(uid))).data();
      await authorizeManager(transaction, profile);
      const activity = (await transaction.get(activities.doc(activityId))).data();
      requireScope(profile, activity);
      return operation(transaction, activity);
    });
  }

  function rosterRow(id, activityId, record, profile) {
    if (!isDocumentId(record.studentId) || id !== pairId(activityId, record.studentId)) {
      invalidState('The stored enrollment ID is invalid.', 'INVALID_ENROLLMENT');
    }
    return {
      enrollment: enrollmentResult(id, record, activityId, record.studentId),
      displayName: typeof profile?.displayName === 'string' ? profile.displayName.trim().slice(0, 100) || null : null,
    };
  }

  async function lookupParticipant(uid, data) {
    rosterRequest(uid, data, ['email']);
    const email = typeof data.email === 'string' ? data.email.trim().toLowerCase() : '';
    if (email.length > 254 || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/u.test(email)) {
      throw new HttpsError('invalid-argument', 'Enter an exact email address.');
    }
    return rosterTransaction(uid, data.activityId, async (transaction, activity) => {
      if (activity.status !== 'PUBLISHED') invalidState('The activity is not published.', 'ACTIVITY_UNPUBLISHED');
      if (activity.startsAt <= now()) invalidState('The enrollment window has closed.', 'ACTIVITY_STARTED');
      const matches = await transaction.get(users.where('email', '==', email).limit(2));
      if (matches.docs.length !== 1) return { participant: null };
      const match = matches.docs[0];
      try {
        await requireParticipant(db, transaction, match.data());
      } catch (failure) {
        if (failure instanceof HttpsError && failure.code === 'permission-denied') return { participant: null };
        throw failure;
      }
      return { participant: { studentId: match.id, displayName: match.data().displayName } };
    });
  }

  async function getParticipant(uid, data) {
    rosterRequest(uid, data, ['studentId']);
    const id = pairId(data.activityId, data.studentId);
    return rosterTransaction(uid, data.activityId, async (transaction) => {
      const row = (await transaction.get(enrollments.doc(id))).data();
      if (!row) return { participant: null };
      requireEnrollment(row, data.activityId, data.studentId);
      const profile = (await transaction.get(users.doc(data.studentId))).data();
      return { participant: rosterRow(id, data.activityId, row, profile) };
    });
  }

  async function listParticipants(uid, data) {
    rosterRequest(uid, data, [], ['after']);
    const after = data.after;
    let afterTime;
    if (Object.hasOwn(data, 'after')) {
      onlyFields(after, ['id', 'updatedAt']);
      const prefix = `v1.${Buffer.from(data.activityId).toString('base64url')}.`;
      if (!isDocumentId(after.id) || !after.id.startsWith(prefix)) {
        throw new HttpsError('invalid-argument', 'Invalid roster cursor.');
      }
      afterTime = parseTimestamp(after.updatedAt);
    }
    return rosterTransaction(uid, data.activityId, async (transaction) => {
      const query = enrollments.where('activityId', '==', data.activityId)
        .orderBy('updatedAt', 'desc').orderBy(FieldPath.documentId(), 'desc');
      const page = afterTime === undefined ? query : query.startAfter(afterTime, after.id);
      const result = await transaction.get(page.limit(26));
      const rows = result.docs.slice(0, 25);
      const ids = [...new Set(rows.map((row) => row.get('studentId')).filter(isDocumentId))];
      const profiles = ids.length ? await transaction.getAll(...ids.map((id) => users.doc(id))) : [];
      const names = new Map(profiles.map((profile) => [profile.id, profile.data()]));
      return {
        participants: rows.map((row) => rosterRow(row.id, data.activityId, row.data(), names.get(row.get('studentId')))),
        hasMore: result.docs.length > 25,
      };
    });
  }

  return {
    readOwn,
    listOwn,
    listParticipants,
    getParticipant,
    lookupParticipant,
    addParticipant: (uid, data) => run(uid, data, 'enroll', true),
    removeParticipant: (uid, data) => run(uid, data, 'cancel', true),
    enroll: (uid, data) => run(uid, data, 'enroll'),
    cancel: (uid, data) => run(uid, data, 'cancel'),
    complete: (uid, data) => run(uid, data, 'complete'),
  };
}
