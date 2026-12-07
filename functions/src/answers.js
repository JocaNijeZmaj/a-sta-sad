import { FieldValue, Timestamp } from 'firebase-admin/firestore';
import { HttpsError } from 'firebase-functions/v2/https';
import { parseTimestamp, requireActiveProfile } from './enrollments.js';
import { isDocumentId } from './pairId.js';

const answerRoles = new Set(['PROFESSOR', 'STUDENT']);
const answerUuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const countValid = (value) => Number.isInteger(value) && value >= 0 && value <= 2147483647;

function readRequest(uid, action, data) {
  if (!uid) throw new HttpsError('unauthenticated', 'Sign-in is required.');
  const fields = {
    publish: ['questionId', 'answerId', 'body'],
    edit: ['answerId', 'body', 'revision'],
    remove: ['answerId', 'revision'],
  }[action];
  if (!fields || !isDocumentId(uid) || !data || typeof data !== 'object' || Array.isArray(data) ||
      Object.keys(data).length !== fields.length || !fields.every((field) => Object.hasOwn(data, field)) ||
      !isDocumentId(data.answerId) ||
      (action === 'publish' && (!isDocumentId(data.questionId) || !answerUuid.test(data.answerId)))) {
    throw new HttpsError('invalid-argument', 'Invalid answer request.');
  }
  const body = typeof data.body === 'string' ? data.body.trim() : '';
  if (action !== 'remove' && (!body || body.length > 3000)) {
    throw new HttpsError('invalid-argument', 'An answer must contain up to 3000 characters.');
  }
  return { ...data, body, revision: action === 'publish' ? null : parseTimestamp(data.revision) };
}

function requireAnswer(answer, uid) {
  if (!answer) throw new HttpsError('not-found', 'The answer is unavailable.');
  if (answer.authorId !== uid) throw new HttpsError('permission-denied', 'The answer belongs to another user.');
  if (!isDocumentId(answer.questionId) || !['PUBLISHED', 'HIDDEN'].includes(answer.status) ||
      !(answer.createdAt instanceof Timestamp) || !(answer.updatedAt instanceof Timestamp) ||
      answer.updatedAt < answer.createdAt || !countValid(answer.upvoteCount) || typeof answer.body !== 'string') {
    throw new HttpsError('failed-precondition', 'The stored answer is malformed.', 'INVALID_DATA');
  }
}

export async function mutateAnswer(db, uid, action, data) {
  const request = readRequest(uid, action, data);
  const answerRef = db.collection('answers').doc(request.answerId);
  return db.runTransaction(async (transaction) => {
    const profile = (await transaction.get(db.collection('users').doc(uid))).data();
    await requireActiveProfile(db, transaction, profile, answerRoles, 'ANSWER_ACCESS');
    const answer = (await transaction.get(answerRef)).data();
    if (answer || action !== 'publish') requireAnswer(answer, uid);
    const questionId = request.questionId ?? answer.questionId;
    const questionRef = db.collection('questions').doc(questionId);
    const question = (await transaction.get(questionRef)).data();
    if (question?.status !== 'PUBLISHED') throw new HttpsError('not-found', 'The question is unavailable.');
    const count = question.publishedAnswerCount;
    if (!countValid(count)) throw new HttpsError('failed-precondition', 'Invalid answer count.', 'INVALID_DATA');

    const updatedAt = FieldValue.serverTimestamp();
    const result = { answerId: request.answerId };
    if (action === 'publish') {
      if (answer) {
        if (answer.questionId === questionId && answer.status === 'PUBLISHED' && answer.body === request.body) return result;
        throw new HttpsError('already-exists', 'This publication ID has already been used.', 'ANSWER_CONFLICT');
      }
      if (!countValid(count + 1)) throw new HttpsError('failed-precondition', 'Invalid answer count.', 'INVALID_DATA');
      transaction.create(answerRef, {
        questionId, authorId: uid, body: request.body, status: 'PUBLISHED',
        createdAt: updatedAt, updatedAt, upvoteCount: 0,
      });
      transaction.update(questionRef, { publishedAnswerCount: count + 1, updatedAt });
      return result;
    }

    if (answer.status === 'HIDDEN' && action === 'remove') return result;
    if (answer.status !== 'PUBLISHED') throw new HttpsError('not-found', 'The answer is unavailable.');
    if (action === 'edit' && answer.body === request.body) return result;
    if (!request.revision.isEqual(answer.updatedAt)) {
      throw new HttpsError('failed-precondition', 'The answer has changed.', 'ANSWER_CONFLICT');
    }

    if (action === 'edit') {
      transaction.update(answerRef, { body: request.body, updatedAt });
    } else {
      if (count === 0) throw new HttpsError('failed-precondition', 'Invalid answer count.', 'INVALID_DATA');
      const parentPatch = { publishedAnswerCount: count - 1, updatedAt };
      if (question.acceptedAnswerId === request.answerId) parentPatch.acceptedAnswerId = FieldValue.delete();
      transaction.update(answerRef, { status: 'HIDDEN', updatedAt });
      transaction.update(questionRef, parentPatch);
    }
    return result;
  });
}
