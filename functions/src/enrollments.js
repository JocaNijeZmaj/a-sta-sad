import { FieldPath, FieldValue, Timestamp } from 'firebase-admin/firestore';
import { HttpsError } from 'firebase-functions/v2/https';
import { isDocumentId, pairId } from './pairId.js';

const participantRoles = new Set(['STUDENT', 'HIGHSCHOOL_STUDENT']);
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

function parseTimestamp(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value) || Object.keys(value).length !== 2 ||
      !Object.hasOwn(value, 'seconds') || !Object.hasOwn(value, 'nanoseconds') ||
      !Number.isSafeInteger(value.seconds) || value.seconds < -62135596800 || value.seconds > 253402300799 ||
      !Number.isInteger(value.nanoseconds) || value.nanoseconds < 0 || value.nanoseconds >= 1_000_000_000) {
    throw new HttpsError('invalid-argument', 'Invalid enrollment timestamp.');
  }
  return new Timestamp(value.seconds, value.nanoseconds);
}

function validAudit(data) {
  return data.createdAt instanceof Timestamp && data.updatedAt instanceof Timestamp && data.createdAt <= data.updatedAt;
}

async function requireParticipant(db, transaction, profile) {
  function deny() {
    throw new HttpsError('permission-denied', 'An eligible active participant profile is required.');
  }

  if (!profile || profile.status !== 'ACTIVE' || !participantRoles.has(profile.role) ||
      Object.keys(profile).some((field) => !profileFields.has(field)) ||
      typeof profile.displayName !== 'string' || !profile.displayName.length || profile.displayName.length > 100 ||
      typeof profile.email !== 'string' || !profile.email.length || profile.email.length > 254 ||
      (profile.phone != null && typeof profile.phone !== 'string') || !validAudit(profile) ||
      (profile.schoolId != null && !isDocumentId(profile.schoolId)) ||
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

export function enrollmentOperations(db, { now = Timestamp.now } = {}) {
  async function run(uid, data, action) {
    const request = requestFor(uid, data, action);
    const profileRef = db.collection('users').doc(uid);
    const activityRef = db.collection('activities').doc(request.activityId);
    const enrollmentRef = db.collection('enrollments').doc(request.id);

    return db.runTransaction(async (transaction) => {
      const profile = await transaction.get(profileRef);
      await requireParticipant(db, transaction, profile.data());
      const [activityDoc, enrollmentDoc] = await transaction.getAll(activityRef, enrollmentRef);
      const activity = activityDoc.data();
      const current = enrollmentDoc.data();
      requireActivity(activity);
      requireEnrollment(current, request.activityId, uid, activity.reservedSeatCount);

      // Read the trusted clock on each attempt, after reading state protected by this transaction.
      const { status, seats, note, unchanged } = transition(action, request, activity, current, now());
      const outcome = { enrollmentId: request.id, activityId: request.activityId, status, changed: !unchanged };
      if (unchanged) return outcome;

      const updatedAt = FieldValue.serverTimestamp();
      if (!current) {
        transaction.create(enrollmentRef, { activityId: request.activityId, studentId: uid, status, createdAt: updatedAt, updatedAt });
      } else {
        const patch = action === 'enroll'
          ? { cancellationReason: FieldValue.delete(), completionNote: FieldValue.delete() }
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

  return {
    readOwn,
    listOwn,
    enroll: (uid, data) => run(uid, data, 'enroll'),
    cancel: (uid, data) => run(uid, data, 'cancel'),
    complete: (uid, data) => run(uid, data, 'complete'),
  };
}
