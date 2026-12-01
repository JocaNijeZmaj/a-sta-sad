# Privileged roles and local admin bootstrap

FB-07 implements local, server-side account management. Firebase Auth supplies the verified caller UID. Firestore `users/{uid}` is the sole source of `role`, `status`, and `schoolId`. An email address is contact information, never evidence of a role. The checked-in Firestore rules still deny all client access.

## Trust boundary

- Authenticated callable requests identify their caller through Firebase's verified `request.auth.uid`. The server requires their current profile to be `ADMIN` and `ACTIVE` and their Auth account to be enabled. The actor's profile is read again in the same transaction as each protected write, so a concurrent demotion or ban invalidates the write. The Admin SDK bypasses client rules and performs these checks itself. [Callable authentication](https://firebase.google.com/docs/functions/callable) · [Firestore rules and server SDKs](https://firebase.google.com/docs/firestore/security/rules-conditions)
- Custom Claims would avoid some authorization reads but would duplicate role and school scope here. Claim changes reach clients at reauthentication, token renewal, or a forced `getIdToken(true)` refresh. FB-07 stores neither role nor school claims. No claim refresh is needed for these operations because every call checks the live profile. [Custom Claims propagation](https://firebase.google.com/docs/auth/admin/custom-claims)
- `createPrivilegedAccount` accepts only `email`, `displayName`, an allowed target role (`ADMIN`, `PROFESSOR`, or `STUDENT`), and optional `schoolId`. Professors require a valid school. The Auth account is created disabled without a password. The server creates the complete profile using its Auth UID and only then enables the account. Duplicate emails never update or promote existing accounts.
- When profile validation fails before commit, the server attempts to delete the disabled account it just created. If the profile commit is uncertain, it leaves the Auth account disabled for operator reconciliation. If activation is uncertain, any enabled account already has a committed, authorized profile. Inspect both records before retrying. The callable does not return credentials or deliver invitations.
- `updateManagedIdentity` accepts a target `uid` and only `role` and/or `schoolId`. It rejects self-edits, an invalid stored role or status, an invalid school, and school changes that would leave a mismatched program. `status` is protected and is not editable through this callable. Ordinary self-registration and profile provisioning remain FB-08 work.

## Start the local services

From the repository root, with a JDK on `PATH` for Firestore, run:

```bash
npm exec --yes --package=node@22 -- npm ci --prefix functions --ignore-scripts
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:start \
  --only auth,firestore,functions --project a-sta-sad-dev
```

The Functions emulator binds only to `127.0.0.1:5001`. Auth and Firestore keep ports `9099` and `8080`. The supported project IDs are `a-sta-sad-dev` for the Android debug workflow and `demo-asta-sad-fb07` for isolated backend tests. Use the same project ID for all services in a run. No Firebase CLI sign-in, global install, or service account key is required. Emulator tokens and endpoints are for local testing and must not be exposed as a trusted service.

## Bootstrap the first administrator

1. Open the local Auth Emulator UI at `http://127.0.0.1:4000/auth`. Create or select a disposable account under operator control, and copy its exact Auth UID. The account must be enabled and have a verified email. For a disposable emulator-only account, the operator may mark its email verified using the optional command below.
2. In a separate terminal, set the same project ID and both emulator hosts. Replace the placeholder UID with the selected UID:

```bash
export GCLOUD_PROJECT=a-sta-sad-dev
export FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099
export FIRESTORE_EMULATOR_HOST=127.0.0.1:8080
export FB07_ADMIN_UID='<selected Auth UID>'

# Optional, for a disposable local account whose email is not yet marked verified.
npm exec --yes --package=node@22 -- node --input-type=module -e '
  import { localAdminSdk } from "./functions/src/adminSdk.js";
  const { auth } = localAdminSdk(process.env.GCLOUD_PROJECT);
  await auth.updateUser(process.env.FB07_ADMIN_UID, { emailVerified: true });
'

npm exec --yes --package=node@22 -- node functions/scripts/bootstrap-admin.js \
  --project "$GCLOUD_PROJECT" --uid "$FB07_ADMIN_UID"
```

3. In the **Firestore** tab of the local Emulator UI, inspect `users/<selected Auth UID>` for `role: ADMIN`, `status: ACTIVE`, and server timestamps. Check `_internal/adminBootstrap` for the matching UID and marker timestamp. Repeating the CLI command should be rejected.

Bootstrap is an operator command, not a callable function. The tool requires both exact loopback emulator hosts and refuses unsupported or mismatched project IDs before initializing the SDK. It writes the profile and permanent marker in one transaction, only when the marker, target profile, and any existing admin are absent. Removing the first admin does not reopen bootstrap. In-memory emulator data is lost on a clean emulator restart unless explicitly exported and reimported. Operator recovery and a future keyless cloud bootstrap are separate work.

## Tests and current limitations

Stop other Firebase emulator runs first. This command starts a fresh isolated project and tears it down afterward:

```bash
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec \
  --only auth,firestore,functions --project demo-asta-sad-fb07 "npm --prefix functions test"
```

Use the existing [Android login/logout procedure](../README.md#test-login-and-logout-locally) with the `a-sta-sad-dev` emulator project for the app regression check. The app has no client integration for these callables. Auth sign-in works independently of Firestore roles, and ID-03 will add role-aware navigation. FB-09 will define which Firestore profile reads and edits clients can perform. No client access is enabled by this work.

Local emulator development needs no Blaze billing. A future Cloud Functions deployment would require Blaze and review of runtime IAM, disabled-account reconciliation, onboarding, auditing, and cloud verification. These handlers intentionally reject non-emulator execution. [Cloud Functions billing and local development](https://firebase.google.com/docs/functions/faq-and-troubleshooting)
