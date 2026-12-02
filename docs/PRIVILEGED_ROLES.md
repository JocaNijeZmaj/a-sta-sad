# Privileged roles and local admin bootstrap

FB-07 implements local, server-side account management. Firebase Auth supplies the verified caller UID. Firestore `users/{uid}` is the sole source of `role`, `status`, and `schoolId`. An email address is contact information, never evidence of a role. FB-09 defines [client and catalog permissions](FIRESTORE_SCHEMA.md#fb-09-client-permissions).

## Trust boundary

- Authenticated callable requests identify their caller through Firebase's verified `request.auth.uid`. The server requires their current profile to be `ADMIN` and `ACTIVE` and their Auth account to be enabled. The actor's profile is read again in the same transaction as each protected write, so a concurrent demotion or ban invalidates the write. The Admin SDK bypasses client rules and performs these checks itself. [Callable authentication](https://firebase.google.com/docs/functions/callable) · [Firestore rules and server SDKs](https://firebase.google.com/docs/firestore/security/rules-conditions)
- Custom Claims would avoid some authorization reads but would duplicate role and school scope here. Claim changes reach clients at reauthentication, token renewal, or a forced `getIdToken(true)` refresh. FB-07 stores neither role nor school claims. No claim refresh is needed for these operations because every call checks the live profile. [Custom Claims propagation](https://firebase.google.com/docs/auth/admin/custom-claims)
- `createPrivilegedAccount` accepts only `email`, `displayName`, a target role (`ADMIN`, `PROFESSOR`, `STUDENT`, or `HIGHSCHOOL_STUDENT`), and optional `schoolId`. Professors require a valid school. The Auth account is created disabled without a password. The server creates the complete profile using its Auth UID and only then enables the account. Duplicate emails never update or promote existing accounts.
- When profile validation fails before commit, the server attempts to delete the disabled account it just created. If the profile commit is uncertain, it leaves the Auth account disabled for operator reconciliation. If activation is uncertain, any enabled account already has a committed, authorized profile. Inspect both records before retrying. The callable does not return credentials or deliver invitations.
- `updateManagedIdentity` accepts a target `uid` and a field allowlist of `displayName`, `phone`, `role`, and `schoolId`. It rejects self-edits and invalid school or program assignments. Android sends the profile revision from `updatedAt` to prevent stale writes. Email is read-only because changing the sign-in address needs a separate verified Auth workflow. Ordinary self-registration remains separate.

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

Use the [Android login/logout procedure](../README.md#test-login-and-logout-locally) with the `a-sta-sad-dev` emulator project for the app regression check. The integration suite provisions and sets a first password for each role and verifies sign-in, stale edits, retained enrollment references, and concurrent admin bans. Run the backend unit tests without emulators with `node --test functions/test/accountManagement.test.js`.

## Verify Android user management

1. Start all three services using the `a-sta-sad-dev` command above. In a second terminal, seed a fresh session. Enter a disposable password when prompted.

   ```sh
   read -rs FB05_EMULATOR_PASSWORD; export FB05_EMULATOR_PASSWORD
   FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099 FIRESTORE_EMULATOR_HOST=127.0.0.1:8080 \
     npm --prefix functions run seed -- --project a-sta-sad-dev --bootstrap-uid fb05-admin-01
   ```

2. Launch the Android debug build with local routing and sign in as `fb05-admin-01@example.invalid`. Open **Upravljaj korisnicima**. Search by name or email and use **Učitaj još** to include more than the first 25 records. Role and status filters apply to loaded pages.
3. Create a disposable account with an `example.invalid` address and select a valid school for a professor. On the new account's details, tap **Zatraži vezu za postavljanje lozinke**. Copy that address's password-reset link from the Auth emulator terminal. If the link contains `10.0.2.2`, open it on the development computer with the host changed to `127.0.0.1` and keep the rest of the URL intact. Choose a password in the reset page, then sign in through the Android login screen and verify the expected dashboard. The Auth emulator logs links locally and sends no email. Treat reset links as disposable credentials.
4. With separate admin and target sessions, change the target role and verify the new dashboard. Confirm **Banuj korisnika** and check that the target loses protected access. Confirm **Ponovo aktiviraj nalog** and check that access returns. Confirm **Trajno deaktiviraj nalog** for a disposable user and verify sign-in fails and `users/{uid}` remains in Firestore with `status: BANNED`. Verify a professor or student has no management entry, and an admin cannot edit, ban, or deactivate their own account.

A ban changes the Firestore status and keeps Auth enabled so ID-03 can show the account restriction. Deactivation commits `BANNED` and a private permanent lifecycle marker before disabling Auth. Existing references still resolve to the original UID. If disabling Auth fails, the app continues to deny protected access and the admin can retry the disable from account details. Reactivation of a permanently deactivated account is unsupported. Hard deletion requires a separate reference, retention, and anonymization policy.

Provisioning temporarily records a private lifecycle marker while the committed profile and disabled Auth account are reconciled. If creation reports an uncertain result, inspect both stores before retrying. The private marker collection is outside all client rules. A verified active admin can manage only another account. Each mutation rereads that caller within the transaction, which prevents two admins from concurrently banning or demoting each other and leaving zero active administrators.

Local emulator development needs no Blaze billing. A future Cloud Functions deployment would require Blaze and review of runtime IAM, disabled-account reconciliation, onboarding, auditing, and cloud verification. These handlers intentionally reject non-emulator execution. [Cloud Functions billing and local development](https://firebase.google.com/docs/functions/faq-and-troubleshooting)
