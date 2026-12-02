# Firebase emulator seed data

FB-05 seeds Firebase Authentication and Firestore for local QA and development. It adds 40 matched Auth accounts and profiles, three fictional schools, six programs, ten activities, 45 enrollments, five questions, ten answers, and five upvotes. The activity schedule is fixed around December 8, 2026 so runs reproduce the same past and upcoming events, including full and empty activities. Five questions have accepted professor answers alongside student answers.

## Start and seed

Use Node.js 22, npm, and a JDK supported by the Firebase CLI. From the repository root, install the checked-in backend dependencies with `npm ci --prefix functions`. Stop any emulator process using ports 9099 or 8080 before starting a fresh session.

Choose a disposable password of at least 12 characters. In Bash or Zsh, run the following and then type the password at the hidden prompt and press Enter. Use the same locally chosen value when logging in or verifying from another terminal.

```sh
read -rs FB05_EMULATOR_PASSWORD; export FB05_EMULATOR_PASSWORD
```

Start Auth and Firestore, seed and verify the data, and keep the emulators running until Ctrl+C:

```sh
npm exec --yes --package=firebase-tools -- npm --prefix functions run emulators:seed
```

Open the Emulator Suite UI at `http://127.0.0.1:4000` to inspect Authentication and Firestore. Start the Android **debug** build with the local client configuration and default emulator routing, then sign in with one of the examples below. See the [Android emulator setup](../README.md#3-configure-firebase-for-local-development) for the debug config and local-network permission.

| Role | Example email |
| --- | --- |
| Admin | `fb05-admin-01@example.invalid` or `fb05-admin-02@example.invalid` |
| Professor | `fb05-professor-01@example.invalid` |
| Student | `fb05-student-01@example.invalid` |
| High school student | `fb05-highschool-01@example.invalid` |

All accounts in a seeded session use the password you entered. Keep it in your local shell environment or a local password manager and discard it after use. Stopping the fresh emulator session discards its in-memory data.

## Seed or verify already running emulators

Use these commands from the repository root with `FB05_EMULATOR_PASSWORD` set. They expect Auth and Firestore on the configured loopback endpoints for `a-sta-sad-dev`.

```sh
FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099 FIRESTORE_EMULATOR_HOST=127.0.0.1:8080 npm --prefix functions run seed -- --project a-sta-sad-dev --bootstrap-uid fb05-admin-01
```

```sh
FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099 FIRESTORE_EMULATOR_HOST=127.0.0.1:8080 npm --prefix functions run seed:verify -- --project a-sta-sad-dev
```

The verifier reads the fixture documents and performs all 40 email/password sign-ins against the Auth emulator. A completed seed rerun verifies existing fixtures without rewriting profiles, content, or passwords. A collision, edited fixture, or prior bootstrap with another UID causes the seed to stop. Use a fresh emulator session if an interrupted run reports an orphaned or disabled fixture account. Run one seed process at a time.

The seed calls the existing FB-07 bootstrap with the explicitly selected fixture UID, then provisions the other privileged accounts through the FB-07 service. Both emulator endpoints must satisfy the existing loopback checks. The Functions emulator is optional for this seed because it calls the trusted service in-process.

Use the Emulator Suite UI to inspect the seeded data. FB-09 enables authorized [profile and catalog access](FIRESTORE_SCHEMA.md#fb-09-client-permissions). The current app supports sign-in and sign-out with these accounts. Role-based routing and the full QA-03 walkthrough depend on later tasks.

## Isolated regression test

Run this with the same ports free. It generates disposable credentials and uses a separate demo project ID and a fresh emulator session.

```sh
npm exec --yes --package=firebase-tools -- firebase emulators:exec --only auth,firestore --project demo-asta-sad-fb05 "npm --prefix functions run test:seed"
```
