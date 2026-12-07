# Phase 4 integration and demo readiness

Branch `feature/phase-4` · QA-01 and QA-02 · December 2026

**Decision** · Ready for a local rehearsal. The live Firebase and Android runs are required before signing off the university demonstration. This checkout contained the uncommitted FOR-03/04 work at the start of QA. The audit included those tracked and untracked files. No use-case diagram was found in the checkout, so the checklist uses the Phase 4 scenarios and the repository's role and schema contracts.

## Requirements checklist

`PASS` means the listed verification ran successfully. `FAIL` means a defect was found. `BLOCKED` means the named verification has not run. A pass in a unit test or a source audit does not sign off a device or callable scenario.

| Scenario | Evidence from this run | Full demo verification |
| --- | --- | --- |
| All four roles land on their dashboards. Logout, missing profiles, invalid roles, and bans close protected navigation | PASS · Auth and profile JVM tests, profile Rules checks | BLOCKED · device and live Auth/Firestore |
| Admin creates and edits an activity, cancels and soft-removes it, and switches between past and upcoming activities | PASS · form, revision, status, and Rules checks. A stale feed after edit was fixed | BLOCKED · admin walkthrough on device |
| Admin adds, edits, and removes terms. Existing single-interval activities still display | PASS · schedule transaction, mapping, and boundary tests | BLOCKED · on-device term editor and live callable |
| Admin creates and edits users, provisions a first password, bans, reactivates, and permanently deactivates | PASS · lifecycle and authorization unit tests | BLOCKED · real account/reset flow and live second session |
| Professor manages their school, adds and removes participants, and changes capacity. Cross-school writes are denied | PASS · roster and capacity transaction tests, school-scope Rules checks | BLOCKED · professor walkthrough and live callables |
| Student searches, filters, and sorts activities and opens activity details | PASS · feed and details JVM tests. Focused navigation tests compile | BLOCKED · rendering, scrolling, and Back on device |
| Student and high-school student can enroll. Full activities reject enrollment. Cancellation needs a reason, completion requires the event to have ended, and history is retained | PASS · Android and atomic backend tests. Back during the pending mutation was fixed | BLOCKED · live signup, full-state, cancel, completion, and history walkthrough |
| High-school student publishes a question and can read the answers. Student and professor can answer, edit, and remove their own answers. Counts stay correct | PASS · forum and answer JVM tests, backend concurrency tests, and Rules checks | BLOCKED · Android and callable integration |
| Unauthorized users cannot edit identity, catalogs, activities, enrollments, questions, answers, or counters outside their assigned scope | PASS · in-process Rules and backend authorization checks | BLOCKED · full Firebase Rules and callable suites |
| Release has no app emulator routing or local cleartext manifest configuration | PASS · source-set and Gradle configuration audit | BLOCKED · inspect a freshly assembled release APK |
| Loading, empty, error, retry, long text, keyboard/scroll, and recovery from a dropped connection | PASS · applicable JVM state tests and AAPT2 resource compilation | BLOCKED · physical rendering and offline recovery on device |

School and program repositories and rules exist. School/program management UI, statistics, ordinary self-profile editing, forum voting, accepting an answer, and moderation are outside the requested Phase 4 demo. The broader QA backlog references some of those workflows. Existing accepted-answer badges are in scope.

## Test results and evidence

| Check | Result | Evidence |
| --- | --- | --- |
| Android debug and release Kotlin, JVM, and instrumentation sources | PASS | Compiled directly with the cached Kotlin and Compose toolchain. All 122 JVM tests passed. Instrumentation sources compiled but did not execute. |
| Android resources, Firestore index JSON, JavaScript syntax, and patch whitespace | PASS | AAPT2 resource compilation, JSON parser, `node --check`, and `git diff --check`. |
| Backend unit tests | PASS | Node 22 ran all 30 account lifecycle, enrollment, scheduling, and answer tests. |
| Seed fixtures, emulator safety guards, and indexed activity query definitions | PASS | Three offline tests verified fixture relationships, safety checks, and index coverage. Live seeding and all 40 Auth sign-ins are separate checks. |
| In-process Firestore Rules engine | PASS | 264 compile/evaluation checks passed, including role gates, explicit-term protection, roster-related client denials, and forum read/write policy. This run bypassed emulator startup and cannot verify the client API or composite-index behavior. |
| Android Gradle assembly, Gradle JVM task, and lint | BLOCKED | Shared Gradle wrapper lock writes were denied. With a writable Gradle cache, Gradle still failed before running tasks because its file-lock listener could not open a socket. No new lint result or APK was produced. |
| Firestore Rules suites, FB-07 and FB-13 callable suites, seed and activity fixture integration | BLOCKED | Firebase CLI failed before launching the tests. Sandbox policy rejected loopback listeners, including ports 8080 and 9099. |
| Android connected tests and manual QA | BLOCKED | ADB could not create its local server socket on port 5037. |
| Git and release routing audit | PASS | No tracked or pending credential file was found. The Android emulator application, host, and network config are debug-only. The default callable origin is empty. No cloud deployment or billing operation was run. |

### Defects fixed

| ID | Severity | Confirmed issue | Fix and verification |
| --- | --- | --- | --- |
| QA-01-A | High | The toolbar and system Back could close Activity Details during an enrollment mutation. The parent could read the old enrollment while the server was still processing the write. | Track all three enrollment mutations as pending and keep the detail route open during submission. JVM tests cover the pending state. The navigation test holds a cancellation in flight and checks both Back paths, then verifies the refreshed history after cancellation. Test compiled. |
| QA-02-A | Medium | Editing an activity from the shared feed returned to the previous feed snapshot. The feed also retained seat counts after enrollment mutations. | Mark the existing activity lists for refresh on save and enrollment actions. The existing filter state stays in the feed model. The navigation test verifies an edited title after Back. Test compiled. |
| QA-02-B | Low | Dashboard text described working controls as future functionality, and Profile implied that self-edit was available. | Updated the Serbian copy to describe the current actions. Resources compiled. |

No completed offline test remained failing. The two navigation fixes still need an on-device run.

## Commands for a local Mac

Run from the repository root. Use Android Studio's JDK, Android SDK tools, Node.js 22, and npm. Keep `app/src/debug/google-services.json` local and ignored. Use the debug variant with default emulator routing. [Android setup](../README.md#3-configure-firebase-for-local-development)

### Builds and offline tests

```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"

./gradlew :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest
npm exec --yes --package=node@22 -- npm ci --prefix functions --ignore-scripts
npm exec --yes --package=node@22 -- npm install --prefix functions/test/rules --no-package-lock --ignore-scripts
npm exec --yes --package=node@22 -- node --test functions/test/accountManagement.test.js functions/test/enrollments.test.js functions/test/answers.test.js
npm exec --yes --package=node@22 -- node --test --test-name-pattern='deterministic fixtures|reject unsafe emulator|checked-in indexes' functions/test/emulatorSeed.test.js functions/test/activitySeed.test.js
```

Build outputs are in `app/build/outputs/apk/`. Review the new lint report in `app/build/reports/lint-results-debug.html`. With Android SDK Build-Tools installed, the following two searches should find zero matches in the new release APK.

```sh
release_apk=app/build/outputs/apk/release/app-release-unsigned.apk
test -s "$release_apk"
qa_aapt2="$(find "$ANDROID_HOME/build-tools" -type f -name aapt2 | sort | tail -n 1)"
test -x "$qa_aapt2"
"$qa_aapt2" dump xmltree "$release_apk" --file AndroidManifest.xml |
  rg 'FirebaseDevApplication|firebase_network_security_config|ACCESS_LOCAL_NETWORK'
unzip -p "$release_apk" 'classes*.dex' | strings |
  rg '10\.0\.2\.2|FirebaseDevApplication'
```

### Isolated Firebase integration and Rules tests

Stop any running Firebase emulator session first. Run these commands one at a time. Every command starts its own isolated project on the same loopback ports and tears it down when finished. The activity and seed suites each need a fresh run, even though they use the same project ID.

```sh
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only auth,firestore,functions --project demo-asta-sad-fb07 "npm --prefix functions test"
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only auth,firestore,functions --project demo-asta-sad-fb13 "npm --prefix functions run test:enrollments:emulator"
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-fb09 "npm --prefix functions/test/rules test"
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-fb12 "npm --prefix functions/test/rules run test:activities"
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only firestore --project demo-asta-sad-forum "npm --prefix functions/test/rules run test:questions"
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only auth,firestore --project demo-asta-sad-fb05 "npm --prefix functions run test:seed"
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:exec --only auth,firestore --project demo-asta-sad-fb05 "npm --prefix functions run test:activities"
```

The FB-13 suite also runs roster, time-slot, and answer callable checks. [Enrollment transaction coverage](ENROLLMENT_TRANSACTIONS.md#verify-locally)

### Start and verify the demo session

Terminal 1 starts the local services and stays open throughout the rehearsal.

```sh
npm exec --yes --package=node@22 --package=firebase-tools -- firebase emulators:start --only auth,firestore,functions --project a-sta-sad-dev
```

In terminal 2, enter a disposable password of at least 12 characters at the hidden prompt. The verifier signs in all 40 accounts locally. Run it before instrumentation or demo edits, when the fixture documents are still pristine.

```sh
read -rs FB05_EMULATOR_PASSWORD
export FB05_EMULATOR_PASSWORD
export FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099
export FIRESTORE_EMULATOR_HOST=127.0.0.1:8080
npm exec --yes --package=node@22 -- npm --prefix functions run seed -- --project a-sta-sad-dev --bootstrap-uid fb05-admin-01
npm exec --yes --package=node@22 -- npm --prefix functions run seed:verify -- --project a-sta-sad-dev
```

Expect 2 admin, 5 professor, 30 student, and 3 high-school accounts. Data includes 3 fictional schools, 6 programs, 10 activities, 45 enrollments, 5 questions, and 10 answers. Emulator Suite UI is at `http://127.0.0.1:4000`. Keep the seeded session running between roles. Restart and reseed once before the live demo if the rehearsal or tests changed fixtures. [Seed guarantees and safe reruns](EMULATOR_SEED.md)

### Android instrumentation

Use one Android emulator, or two for the live ban/reactivation check. With a single emulator selected, run the following in terminal 2. Grant the debug app local-network access on API 37+ after installing it. APK installation and device tests can restart or sign out the app, so run these before the walkthrough. Run the suite with fixture-count assertions before mutation-heavy suites.

```sh
"$ANDROID_HOME/platform-tools/adb" devices
./gradlew :app:installDebug
# Only needed on an Android 17 / API 37+ emulator.
"$ANDROID_HOME/platform-tools/adb" shell pm grant rs.astasad.app android.permission.ACCESS_LOCAL_NETWORK

qa_android() {
  local test_class="$1"
  shift
  ./gradlew :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=$test_class" "$@"
}
qa_android rs.astasad.app.navigation.RoleNavigationTest
qa_android rs.astasad.app.data.repository.firebase.FirebaseAuthEmulatorTest -Pandroid.testInstrumentationRunnerArguments.fb06AuthEmulator=true
qa_android rs.astasad.app.features.activities.ActivityFeedEmulatorTest -Pandroid.testInstrumentationRunnerArguments.act01FeedEmulator=true "-Pandroid.testInstrumentationRunnerArguments.act01SeedPassword=$FB05_EMULATOR_PASSWORD"
qa_android rs.astasad.app.data.repository.firebase.FirebaseCatalogEmulatorTest -Pandroid.testInstrumentationRunnerArguments.fb10CatalogEmulator=true "-Pandroid.testInstrumentationRunnerArguments.fb10SeedPassword=$FB05_EMULATOR_PASSWORD"
qa_android rs.astasad.app.data.repository.firebase.FirebaseActivityEmulatorTest -Pandroid.testInstrumentationRunnerArguments.fb12ActivityEmulator=true "-Pandroid.testInstrumentationRunnerArguments.fb12SeedPassword=$FB05_EMULATOR_PASSWORD"
qa_android rs.astasad.app.data.repository.firebase.FirebaseEnrollmentEmulatorTest -Pandroid.testInstrumentationRunnerArguments.fb14EnrollmentEmulator=true "-Pandroid.testInstrumentationRunnerArguments.fb14SeedPassword=$FB05_EMULATOR_PASSWORD"
qa_android rs.astasad.app.data.repository.firebase.FirebaseQuestionEmulatorTest -Pandroid.testInstrumentationRunnerArguments.forumEmulator=true "-Pandroid.testInstrumentationRunnerArguments.forumSeedPassword=$FB05_EMULATOR_PASSWORD"
qa_android rs.astasad.app.data.repository.firebase.FirebaseAnswerEmulatorTest -Pandroid.testInstrumentationRunnerArguments.forumEmulator=true "-Pandroid.testInstrumentationRunnerArguments.forumSeedPassword=$FB05_EMULATOR_PASSWORD"
```

Use only the disposable emulator password for these commands. Keep it out of screenshots, shell transcripts, and committed files. For the optional no-config case, temporarily move the ignored debug JSON outside the project, run the existing test, then restore the JSON.

```sh
qa_android rs.astasad.app.data.repository.firebase.FirebaseAuthEmulatorTest -Pandroid.testInstrumentationRunnerArguments.fb06NoConfig=true
```

## End-to-end demo order

| Role | Seeded sign-in |
| --- | --- |
| Admin | `fb05-admin-01@example.invalid` |
| Professor at Akademija Svetionik | `fb05-professor-01@example.invalid` |
| Student | `fb05-student-01@example.invalid` |
| High-school student | `fb05-highschool-01@example.invalid` |

All use the password chosen for the current local seed. Show the role dashboard after each login and use **Profil → Odjavi se** between roles. Press Back after logout to verify protected screens are gone.

1. **Admin preparation.** Create future disposable activities `QA Termini`, `QA Prijave` with one seat, and `QA Završetak` with capacity of at least one. Edit title or location and return to the feed. Add a second and third non-overlapping term to `QA Termini`, edit one, and remove one after confirmation. Verify the same activity shows its remaining terms and shared capacity. Use a separate disposable activity to demonstrate cancel, the **Otkazane** list, then soft removal and the **Uklonjene** list. Show both the past and upcoming filters.
2. **Admin accounts.** Create a disposable account such as `qa-student@example.invalid`. Edit its display name, request the onboarding password-reset link, and finish setup in the local Auth UI. Use the disposable account to show login, ban with a second admin session, loss of protected access, reactivation, then permanent deactivation and sign-in rejection. The Auth UID and references should remain. Also verify that self-ban/deactivation are unavailable. [Local onboarding and lifecycle walkthrough](PRIVILEGED_ROLES.md#verify-android-user-management)
3. **Professor.** With `fb05-professor-01`, open the own-school fixture **Otvorena vrata digitalnog studija** (`fb05-activity-04`) from **Upravljaj aktivnostima**. In the roster, find `fb05-student-02@example.invalid`, add the participant, and observe one extra reservation. Try capacity below the reservation count, set a valid value, remove the participant, and verify the cancelled row and one released seat. Open a different school's published activity in the shared feed and verify there is no edit or roster action. The callable tests exercise direct cross-school requests. Seeded fixture dates are tied to December 2026. If the current date is outside its enrollment window, use a disposable future activity for the same school.
4. **Student and high-school enrollment.** As the student, use title search, school/type/date filters, and both sort directions. Open `QA Prijave` and take its only seat. As the high-school student, verify it is full and cannot be booked. Return as the student, open **Profil → Moje prijave**, and cancel. Verify an empty reason cannot be submitted, then enter a reason and confirm the free seat. As the high-school student, enroll in the released seat.
5. **Completion.** As the student, enroll in `QA Završetak` while it is still upcoming. Confirm the completion action is unavailable. As admin, edit this disposable legacy single-term activity to an interval that ended in the past and leave it published. Return as the student and complete it from **Moje prijave**. Confirm the completed status and unchanged reserved count. The seed's historical participation is already complete or cancelled, so it does not demonstrate the live completion transition.
6. **Forum.** As the high-school student, publish a new question. It should appear at the top with zero answers. Open a seeded question as well to show the existing accepted badge. As professor and student, add an answer each to the new question, edit your own, and remove your own. Check the published count after each change. As admin and high-school student, read the thread and verify there is no answer form. Apply a forum search/filter, open a thread, and press Back to verify the filter survives.
7. **Negative and recovery checks.** Use a disposable Auth-only account to check the absence of protected UI when the profile is missing. With a disposable banned account, verify the Serbian restriction and working logout. On debug only, interrupt connectivity temporarily and check loading, error, Retry, and duplicate-tap handling. Check the longest description/question and keyboard/scroll on the smallest emulator used for the demo. Stop/restart the app while signed in and verify the correct session is restored.

## Limitations and ranked outstanding issues

| Severity | Outstanding item | Release or demo impact |
| --- | --- | --- |
| High | Execute the Gradle build and lint, all isolated Firebase suites, and the Android instrumentation on the local Mac. | The current run validates code and local test logic. It does not validate a packaged APK, live API, or emulator handoff. |
| High | Rehearse the four roles using a freshly seeded session and complete the checklist. | Sign off only after all mandatory live steps pass, especially provisioning/reset, scope denial, the last seat, completion, and answer counts. |
| Medium | Confirm the navigation fixes, keyboard/scroll, and offline retry on the demonstration device. | The code and compiled test coverage are available. Visual and timing behavior is pending. |
| Medium | Demo requires local Auth, Firestore, and Functions. | Trusted Functions run only in the emulators. Leave emulator processes running through the demonstration. |
| Low | Data and search limits are intentional. | Removal permanently deactivates a user while preserving references. Activity and forum text search and admin list filters cover loaded pages. Enrollment and capacity belong to the entire activity across all terms. |

After the local run, record the device/API, tested commit, commands, and PASS/FAIL results in the checklist. Keep a fresh seeded session for the demonstration. Record any failed mandatory step with a reproducible case and expected/actual result before sign-off.
