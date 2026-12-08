import { FieldValue } from 'firebase-admin/firestore';
import { HttpsError } from 'firebase-functions/v2/https';
import { authorizeActivityManager, parseTimestamp, requireScope } from './enrollments.js';
import { isDocumentId } from './pairId.js';

const maxSlots = 24;
const invalid = (message, detail) => new HttpsError('invalid-argument', message, detail);

function hasFields(value, fields) {
  return value && typeof value === 'object' && !Array.isArray(value) &&
    Object.keys(value).length === fields.length && fields.every((key) => Object.hasOwn(value, key));
}

function decodeSlots(input) {
  if (!Array.isArray(input) || input.length < 1 || input.length > maxSlots) {
    throw invalid('Provide between one and 24 activity terms.', 'SLOT_COUNT');
  }
  const ids = new Set();
  const slots = input.map((item) => {
    if (!hasFields(item, ['id', 'startsAt', 'endsAt']) || !isDocumentId(item.id) || ids.has(item.id)) {
      throw invalid('Invalid or duplicate activity term ID.');
    }
    ids.add(item.id);
    const startsAt = parseTimestamp(item.startsAt);
    const endsAt = parseTimestamp(item.endsAt);
    if (startsAt >= endsAt || startsAt.nanoseconds % 1000 || endsAt.nanoseconds % 1000) {
      throw invalid('Invalid activity term interval.', 'SLOT_INTERVAL');
    }
    return { id: item.id, startsAt, endsAt };
  }).sort((a, b) => a.startsAt < b.startsAt ? -1 : a.startsAt > b.startsAt ? 1 : 0);
  if (slots.some((slot, index) => index > 0 && slot.startsAt < slots[index - 1].endsAt)) {
    throw invalid('Activity terms must not overlap.', 'SLOT_OVERLAP');
  }
  return slots;
}

export async function saveActivitySchedule(db, uid, data) {
  if (!uid) throw new HttpsError('unauthenticated', 'Sign-in is required.');
  if (!hasFields(data, ['activityId', 'revision', 'slots']) || !isDocumentId(uid) || !isDocumentId(data.activityId)) {
    throw invalid('Invalid schedule request.');
  }
  const revision = parseTimestamp(data.revision);
  const timeSlots = decodeSlots(data.slots);
  const ref = db.collection('activities').doc(data.activityId);
  const profileRef = db.collection('users').doc(uid);
  return db.runTransaction(async (transaction) => {
    const profile = (await transaction.get(profileRef)).data();
    await authorizeActivityManager(db, transaction, profile, 'ACTIVITY_SCHEDULE_ACCESS');
    const current = (await transaction.get(ref)).data();
    requireScope(profile, current);
    if (current.status === 'REMOVED') {
      throw new HttpsError('failed-precondition', 'The activity has been removed.', 'ACTIVITY_REMOVED');
    }
    if (!revision.isEqual(current.updatedAt)) {
      throw new HttpsError('failed-precondition', 'The activity has changed.', 'STALE_ACTIVITY');
    }
    transaction.update(ref, {
      timeSlots, startsAt: timeSlots[0].startsAt, endsAt: timeSlots.at(-1).endsAt,
      updatedAt: FieldValue.serverTimestamp(),
    });
    return { saved: true };
  });
}
