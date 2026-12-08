import { parseArgs } from 'node:util';
import { localAdminSdk } from '../src/adminSdk.js';
import { privilegedAccounts } from '../src/privilegedAccounts.js';

try {
  const { values } = parseArgs({ options: { project: { type: 'string' }, uid: { type: 'string' } } });
  const { project, uid } = values;
  if (!project || !uid) {
    throw new Error('Usage: node functions/scripts/bootstrap-admin.js --project PROJECT_ID --uid AUTH_UID');
  }
  await privilegedAccounts(localAdminSdk(project)).bootstrapAdmin(uid);
  console.log('Administrator profile and permanent bootstrap marker created.');
} catch (failure) {
  const message = failure.code === 'auth/user-not-found'
    ? 'The selected Auth UID does not exist in the Auth emulator.'
    : failure.message;
  console.error(message);
  process.exitCode = 1;
}
