# Spark architecture and local regression baseline

For the current cloud APK and emulator setup, see [SPARK-12](SPARK_MIGRATION.md#spark-12--firebase-spark-cloud-apk). This document records the SPARK-00 baseline.

SPARK-00 separates the production target from the working Phase 4 emulator baseline. The target uses the Android Firebase SDK directly with Firebase Authentication and Cloud Firestore on Spark. Firestore Security Rules are responsible for authorizing direct client operations. Role, school, ownership, and counter protections continue to apply. The local Firebase Emulator Suite remains the development and regression environment.

## Cleanup audit

| Work | Outcome |
| --- | --- |
| FOR-01/02 in `676d634` | Kept the Firebase question repository, published feed, and high-school question creation. |
| FOR-03/04 | Kept thread navigation and Back behavior, scoped answer reads, answer ordering and pagination, accepted badge, and the own-answer callable transaction. Kept answer models, repositories, Firestore rules, unit tests, local emulator tests, and schema documentation. |
| QA | Kept activity feed refresh after save and enrollment actions, the enrollment write navigation guard, pending mutation states, Serbian copy updates, regression assertions, and the [Phase 4 QA runbook](PHASE_04_QA.md). |
| CLOUD-01 | Removed release cloud selectors, cloud callable routing, runtime Admin SDK activation, and the cloud bootstrap script and deployment guide. Kept explicit SDK initialization as an emulator safety boundary. |
| FREE-01 | Removed the external HTTPS enrollment adapter, server credential loader, Vercel configuration, HTTP runner, external endpoint argument, and adapter-only tests and instructions. Kept the existing callable and rules test suites. |

## Running the baseline

Use the ignored `app/src/debug/google-services.json` for `a-sta-sad-dev` and `rs.astasad.app`. Debug checks the client configuration before it initializes Firebase. Auth and Firestore use the debug application’s emulator endpoints. The local callable URL is compiled only into debug. Release skips SDK initialization and has an empty callable origin, so neither missing nor leftover client configuration activates a connection in this baseline. The direct cloud release path remains pending.

| Already uses direct Firebase SDK in debug | Still requires the local Functions emulator |
| --- | --- |
| Auth/session and protected profile reads | Admin account provisioning, managed account state, updates, ban/reactivation and permanent deactivation |
| School and program reads, creates and updates | Catalog deletion with reference checks |
| Published activity feed and details, activity creation, ordinary edits, cancellation and soft removal | Explicit activity time-slot writes |
| Question feed/details, high-school question publication and scoped answer reads | Answer publication, edits and soft removal |
| Published activity capacity, own enrollment detail/list reads, student signup, self-cancellation, self-completion, scoped roster reads, and manager removal | Exact-email roster lookup and participant addition |

Client Rules permit paired signup and self-cancellation writes. Self-completion updates only the enrollment. Standalone reservation counter changes are denied. The existing Functions wrappers require the local Functions runtime and exact loopback Auth and Firestore hosts. The Admin SDK remains in the Node backend and emulator bootstrap/seed tools. [Local setup and tests](PHASE_04_QA.md#commands-for-a-local-mac)

## Migration progress

SPARK-01 moves own enrollment detail and list reads to the Android Firestore SDK. SPARK-02 through SPARK-04 move signup, self-cancellation, and self-completion to Rules-validated Firestore transactions. SPARK-05 and SPARK-06 move scoped roster reads and manager removal to Firestore. [Migration contracts, tests, and next task](SPARK_MIGRATION.md)

## Cleanup verification

The cached Kotlin toolchain compiled debug, release and instrumentation sources and ran 122 JVM tests. Node.js 22 ran 31 backend unit tests, including a check that all 19 callable exports reject execution outside the Functions emulator, and 3 offline seed/index checks. The in-process Firestore Rules engine passed 264 checks. Gradle assembly and lint, the networked Firebase emulator suite, and ADB were blocked by the sandbox. A fresh APK and live device regression still need the [local QA commands](PHASE_04_QA.md#commands-for-a-local-mac).
