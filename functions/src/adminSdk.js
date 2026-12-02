import { getApps, initializeApp } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { getFirestore } from 'firebase-admin/firestore';

const localProjects = new Set(['a-sta-sad-dev', 'demo-asta-sad-fb07', 'demo-asta-sad-fb05', 'demo-asta-sad-fb13']);

export function localAdminSdk(projectId) {
  if (!localProjects.has(projectId)) {
    throw new Error('Select a supported local Firebase project ID.');
  }
  if (
    process.env.FIREBASE_AUTH_EMULATOR_HOST !== '127.0.0.1:9099' ||
    process.env.FIRESTORE_EMULATOR_HOST !== '127.0.0.1:8080'
  ) {
    throw new Error('Both Firebase emulator hosts must use the configured loopback addresses.');
  }
  for (const configuredId of [process.env.GCLOUD_PROJECT, process.env.GOOGLE_CLOUD_PROJECT]) {
    if (configuredId && configuredId !== projectId) {
      throw new Error('Firebase project IDs must match across services.');
    }
  }

  const name = `fb07-local-${projectId}`;
  const app = getApps().find((candidate) => candidate.name === name) ?? initializeApp({ projectId }, name);
  return { auth: getAuth(app), db: getFirestore(app) };
}
