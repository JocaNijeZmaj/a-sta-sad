import { HttpsError, onCall } from 'firebase-functions/v2/https';
import { mutateAnswer } from './answers.js';
import { saveActivitySchedule } from './activitySchedule.js';
import { localAdminSdk } from './adminSdk.js';
import { enrollmentOperations } from './enrollments.js';
import { privilegedAccounts } from './privilegedAccounts.js';

function emulatorSdk() {
  if (process.env.FUNCTIONS_EMULATOR !== 'true') {
    throw new HttpsError('failed-precondition', 'This backend is available only in the local Functions emulator.');
  }
  try {
    return localAdminSdk(process.env.GCLOUD_PROJECT);
  } catch {
    throw new HttpsError('failed-precondition', 'Both local Firebase emulators must be configured.');
  }
}

const localAccounts = () => privilegedAccounts(emulatorSdk());

export const createPrivilegedAccount = onCall((request) =>
  localAccounts().createPrivilegedAccount(request.auth?.uid, request.data));

export const updateManagedIdentity = onCall((request) =>
  localAccounts().updateManagedIdentity(request.auth?.uid, request.data));

export const deleteCatalogEntry = onCall((request) =>
  localAccounts().deleteCatalogEntry(request.auth?.uid, request.data));

export const getManagedAccountState = onCall((request) =>
  localAccounts().getManagedAccountState(request.auth?.uid, request.data));

export const changeManagedAccountStatus = onCall((request) =>
  localAccounts().changeManagedAccountStatus(request.auth?.uid, request.data));

export const enrollInActivity = onCall((request) =>
  enrollmentOperations(emulatorSdk().db).enroll(request.auth?.uid, request.data));

export const cancelEnrollment = onCall((request) =>
  enrollmentOperations(emulatorSdk().db).cancel(request.auth?.uid, request.data));

export const completeEnrollment = onCall((request) =>
  enrollmentOperations(emulatorSdk().db).complete(request.auth?.uid, request.data));

export const getOwnEnrollment = onCall((request) =>
  enrollmentOperations(emulatorSdk().db).readOwn(request.auth?.uid, request.data));

export const listOwnEnrollments = onCall((request) =>
  enrollmentOperations(emulatorSdk().db).listOwn(request.auth?.uid, request.data));

export const listActivityParticipants = onCall((request) =>
  enrollmentOperations(emulatorSdk().db).listParticipants(request.auth?.uid, request.data));

export const getActivityParticipant = onCall((request) =>
  enrollmentOperations(emulatorSdk().db).getParticipant(request.auth?.uid, request.data));

export const lookupActivityParticipant = onCall((request) =>
  enrollmentOperations(emulatorSdk().db).lookupParticipant(request.auth?.uid, request.data));

export const addActivityParticipant = onCall((request) =>
  enrollmentOperations(emulatorSdk().db).addParticipant(request.auth?.uid, request.data));

export const removeActivityParticipant = onCall((request) =>
  enrollmentOperations(emulatorSdk().db).removeParticipant(request.auth?.uid, request.data));

export const updateActivitySchedule = onCall((request) =>
  saveActivitySchedule(emulatorSdk().db, request.auth?.uid, request.data));

export const publishAnswer = onCall((request) =>
  mutateAnswer(emulatorSdk().db, request.auth?.uid, 'publish', request.data));

export const editOwnAnswer = onCall((request) =>
  mutateAnswer(emulatorSdk().db, request.auth?.uid, 'edit', request.data));

export const removeOwnAnswer = onCall((request) =>
  mutateAnswer(emulatorSdk().db, request.auth?.uid, 'remove', request.data));
