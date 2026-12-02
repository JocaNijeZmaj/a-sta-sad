import { HttpsError, onCall } from 'firebase-functions/v2/https';
import { localAdminSdk } from './adminSdk.js';
import { privilegedAccounts } from './privilegedAccounts.js';

function localAccounts() {
  if (process.env.FUNCTIONS_EMULATOR !== 'true') {
    throw new HttpsError('failed-precondition', 'This backend is available only in the local Functions emulator.');
  }
  try {
    return privilegedAccounts(localAdminSdk(process.env.GCLOUD_PROJECT));
  } catch {
    throw new HttpsError('failed-precondition', 'Both local Firebase emulators must be configured.');
  }
}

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
