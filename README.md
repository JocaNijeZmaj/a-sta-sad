# A šta sad?

**A šta sad?** (*What Now?*) is an Android application designed to connect high school students with universities and colleges through promotional activities and a community-driven question-and-answer forum.

Inspired by the simplicity of Reddit-style discussions, the app helps prospective students explore educational opportunities, ask questions, and get answers from current students and professors. It also gives educational institutions a structured way to organize and manage promotional activities such as school visits, education fairs, and workshops.

> **Project status:** In development — student project for the **Android Programming, 2026/2027** course. This README describes the **target MVP architecture and features**, not a claim that every feature is already implemented.

## Features

The minimum viable product (MVP) has two main areas:

### Promotional activities

- Browse a feed of activities from participating institutions.
- Search and filter activities by school, type, date, or availability.
- View details such as location, schedule, capacity, and description.
- Allow authorized professors to create and manage activities for **their own institution**.
- Allow eligible college students to register, cancel participation, and confirm completion.
- Provide administrators with activity management and basic reporting.

### Q&A forum

- High school students can ask questions about institutions, study programs, and student life.
- College students and professors can post answers.
- Users can browse and search discussions, vote on helpful answers, and report inappropriate content.
- Question authors can mark an answer as accepted.
- Administrators can moderate reported content.

### User roles and permissions

| Capability | Administrator | Professor | College student | High school student |
| --- | :---: | :---: | :---: | :---: |
| Sign in and manage own profile | ✓ | ✓ | ✓ | ✓ |
| Browse activities and forum discussions | ✓ | ✓ | ✓ | ✓ |
| Create and manage promotional activities | All institutions | Own institution | — | — |
| Manage activity participants | All institutions | Own institution | Own registration only | — |
| Ask questions | ✓ | ✓ | ✓ | ✓ |
| Answer forum questions | ✓ | ✓ | ✓ | — |
| Accept an answer | Own questions | Own questions | Own questions | Own questions |
| Manage users and moderate content | ✓ | — | — | — |

Permissions are enforced by backend security rules, not only by hiding buttons in the UI. Some actions, such as creating privileged accounts, may require a trusted backend component.

**Out of scope for the MVP:** video hosting, private messaging, payments, and push notifications. These may be considered later.

## Tech stack

| Layer | Technology |
| --- | --- |
| Platform | Android |
| Language | Kotlin |
| UI | Jetpack Compose + Material Design 3 |
| Architecture | MVVM (Model–View–ViewModel) |
| UI state and async work | ViewModel, StateFlow, Kotlin Coroutines |
| Navigation | Navigation Compose |
| Data access | Repository pattern |
| Authentication | Firebase Authentication (planned) |
| Database | Cloud Firestore (planned) |
| Build | Gradle / Kotlin DSL |
| IDE | Android Studio |

The team should confirm the Firebase setup and exact dependency versions in the project before implementing data-backed features. The Gradle configuration is the source of truth for library versions.

## Getting started

### Prerequisites

- **Android Studio** with an Android SDK installed.
- A compatible **JDK**, as required by the project's Gradle configuration (normally provided by Android Studio).
- An Android emulator or physical Android device with USB debugging enabled.
- Git.
- For Firebase development, Node.js/npm, a compatible JDK for the Emulator Suite, and access to the shared Firebase Android client configuration.

### 1. Clone the repository

```bash
git clone <repository-url>
cd <repository-directory>
```

Replace the placeholders with the actual repository URL and folder name.

### 2. Open the project

1. Open **Android Studio**.
2. Select **Open** and choose the repository folder.
3. Allow **Gradle Sync** to complete and install any requested Android SDK components.

### 3. Configure Firebase for local development

1. Use the existing team project `a-sta-sad-dev` and its registered Android application `rs.astasad.app`. The maintainer manages console access, Email/Password Authentication, and the Cloud Firestore database.
2. Obtain the Android client config from the project maintainer and save it as `app/src/debug/google-services.json`. Git ignores this file. Keep it in the debug source set and keep service account keys and credentials out of the repository. No service account key is needed.
3. Start the local Auth and Firestore emulators from the repository root. This command runs Firebase CLI through npm without installing it globally.

```bash
npm exec --yes --package=firebase-tools -- firebase emulators:start --only auth,firestore --project a-sta-sad-dev
```

   The Firestore emulator uses Java. If `java` is unavailable in your shell, set `JAVA_HOME` to your installed JDK and add its `bin` directory to `PATH` before running the command. See the [Emulator Suite setup guide](https://firebase.google.com/docs/emulator-suite/install_and_configure) for CLI and JDK prerequisites.

4. Run the `app` debug configuration on an Android emulator. It connects through `10.0.2.2` to Auth on port `9099` and Firestore on port `8080`. On the host, the Emulator Suite UI is at `http://127.0.0.1:4000`. The local Firestore rules cover user profiles, schools, and programs. See [the authorization matrix and test commands](docs/FIRESTORE_SCHEMA.md#fb-09-client-permissions).

   On Android 17 (API 37) or later, grant local-network access to the installed debug app before testing Firebase calls. With the Android emulator selected, run:

   ```bash
   adb shell pm grant rs.astasad.app android.permission.ACCESS_LOCAL_NETWORK
   ```

   This development permission is only declared in debug. See [Android's local-network permission guide](https://developer.android.com/privacy-and-security/local-network-permission).

Without `google-services.json`, the emulator debug variant builds and shows a Firebase configuration message. With the file present, debug connects to the local Firebase Auth and Firestore emulators. Use the Functions emulator only for the legacy backend regression suites.

### Cloud APK

Use the **cloudDebug** variant for the Spark project. Put the Firebase Console Android config for `a-sta-sad-dev` and `rs.astasad.app` in `app/src/cloudDebug/google-services.json`, then build and install:

```sh
./gradlew :app:assembleCloudDebug
adb install -r app/build/outputs/apk/cloudDebug/app-cloudDebug.apk
```

The cloud variant needs an internet connection and an invited account. See the [Spark build, bootstrap and verification guide](docs/SPARK_MIGRATION.md#spark-12--firebase-spark-cloud-apk).

#### Test login and logout locally

1. [Start and seed both emulators](docs/EMULATOR_SEED.md#start-and-seed). Keep the locally chosen password for sign-in.
2. In Android Studio, select the **debug** build variant, run the `app` configuration on an Android emulator, and grant the local-network permission on API 37+ as described above.
3. Enter a seeded email and a wrong password. Verify the app shows a credential error and stays on Login. With the correct password, check the matching panel below. From each panel, open **Aktivnosti**, **Pitanja**, and **Profil**.
4. Force-stop and relaunch without clearing app data. Verify the session reopens the correct signed-in area after checking Firestore.
5. In **Profil**, tap **Odjavi se**. Check that Login returns and Back cannot reopen the protected tabs. Repeat for each role.

| Seeded email | Expected panel |
| --- | --- |
| `fb05-admin-01@example.invalid` | Administracija |
| `fb05-professor-01@example.invalid` | Panel za profesore |
| `fb05-student-01@example.invalid` | Panel za studente |
| `fb05-highschool-01@example.invalid` | Panel za srednjoškolce |

Use a disposable emulator session for the following checks:

- While the seeded professor is viewing **Pitanja**, use the Firestore Emulator UI to change only that user's role to `STUDENT`. Verify **Panel za studente** replaces the previous navigation stack.
- Set that user's profile status to `BANNED`. Verify the Serbian blocked-account message replaces all protected tabs and **Odjavi se** works.
- To test a missing profile, create an Auth-only disposable account in the Emulator UI. For invalid role data, set a disposable profile's role to an unknown string. Both cases must keep the graph closed and show Retry and Logout. Rules may return the same permission-denied result for both.
- For unavailable Firestore, sign in, stop the emulator session, and force-stop and relaunch the app. The persisted Auth user alone should show a profile error after the timeout, even if a profile is cached. Restart and reseed with the same password before retrying. If the emulator session lost its account data, sign out and sign in again.

`FirebaseAuthRepository(context)` resolves the configured app on first use. Role navigation requires a server-confirmed Firestore profile and observes it while signed in. Emulator routing is debug-only. Registration, password reset UI, and ordinary profile provisioning are separate tasks.

To run the opt-in auth integration test, start the Auth emulator, select an Android emulator, and use the debug client config and default emulator routing. On API 37 or later, install the debug app and grant local-network access as shown above before running:

```bash
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.fb06AuthEmulator=true \
  -Pandroid.testInstrumentationRunnerArguments.class=rs.astasad.app.data.repository.firebase.FirebaseAuthEmulatorTest
```

The test creates and deletes a disposable user in the local Auth emulator and checks the generated reset code. The emulator does not send a real email.

For operator-only admin bootstrap and privileged-account tests, see [Privileged roles and local bootstrap](docs/PRIVILEGED_ROLES.md). These use the local Auth, Firestore, and Functions emulators.

For a repeatable local dataset with sign-in accounts for all four roles, see [Firebase emulator seed data](docs/EMULATOR_SEED.md).

#### Verify the activity feed locally

Start a fresh seeded Auth and Firestore emulator session using the link above. Run the Android debug build and sign in with each of the four accounts in the table. Open **Aktivnosti**. Check that **Od ideje do prototipa** shows **Akademija Svetionik** and scroll to **Prvi koraci u programiranju**. Upcoming cards show availability from the saved reservation counts. Open **Pitanja** and **Profil**, then sign out before switching accounts.

Search for `  pRoToTiPa ` and verify one matching card. Try a phrase from a description, then combine a school, type, and event-time filter. Switch between **Prvo najranije** and **Prvo najkasnije**, then tap **Poništi filtere**. With more than 25 matching server rows, use **Učitaj još** to include subsequent pages in the search and event-time filter.

Open a filtered card and check its full description, organizing school, times, price, and seat counts. Use **Nazad** and verify the same search, filters, and scroll position. For a student, open an upcoming activity with free seats and check the enrollment information. To check the profile guard, open a detail with a disposable seeded account and set that user's status to `BANNED` in the Firestore Emulator UI. The detail should close as the blocked-account message appears. Use a fresh seeded emulator session for later tests.

With the Android emulator attached and the disposable seed password set in the same terminal, run the four-role device regression:

```sh
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=rs.astasad.app.features.activities.ActivityFeedEmulatorTest \
  -Pandroid.testInstrumentationRunnerArguments.act01FeedEmulator=true \
  "-Pandroid.testInstrumentationRunnerArguments.act01SeedPassword=$FB05_EMULATOR_PASSWORD"
```

#### Offline demo data for UI development

Select the **debug** build variant and open `app/src/debug/java/rs/astasad/app/ui/preview/DemoContentPreviews.kt` in Android Studio. The **Demo activities** and **Demo forum** previews show labeled, fictional content without the Firebase config or emulators.

In debug-only code, use `DemoRepositories.forRole(UserRole.HIGHSCHOOL_STUDENT)` from `rs.astasad.app.data.demo` and pass the repository properties you need to your feature. Any of the four roles can select a fixture profile. This does not sign in a user, switch the app's data source, or grant any real permissions. The repositories support sample reads only. Writes and privileged user/roster reads throw `UnsupportedOperationException`. Text search filters the loaded fixture results. Release builds exclude the fixtures, fakes, and sample previews.

### 4. Build and run

Select the **app** run configuration and an emulator/device, then click **Run** in Android Studio.

Alternatively, from the repository root on macOS/Linux:

```bash
./gradlew :app:assembleDebug
```

On Windows:

```powershell
.\gradlew.bat :app:assembleDebug
```

The command creates a debug APK if the Android project and dependencies are configured correctly.

### 5. Run checks

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
```

Run these commands when the corresponding tasks are available in the checked-out Android project. UI flows and role-specific permissions should also be tested on an emulator/device.

## Architecture

The app follows **MVVM** with a feature-based package structure and a **Repository** abstraction between UI logic and the data source.

```text
Jetpack Compose screen
        ↓ user actions / observes state
ViewModel (StateFlow, validation, UI state)
        ↓
Repository interface
        ↓
Repository implementation
        ↓
Firebase Authentication / Cloud Firestore
(or a fake repository for previews and tests)
```

- **UI / Compose:** Displays state, collects user input, and uses shared Material 3 components.
- **ViewModel:** Owns screen state, handles UI events, performs validation, and calls repositories.
- **Repository:** Exposes data operations without coupling screens to Firebase APIs.
- **Data layer:** Maps remote documents to domain models and handles persistence.
- **Authorization:** Protects privileged operations using Firestore Security Rules and, where needed, trusted backend logic.

### Intended project structure

The exact package name and filenames will be finalized during project setup. The proposed structure is:

```text
app/
└── src/main/java/<package>/
    ├── core/                 # Shared utilities, states, and UI components
    ├── navigation/           # Routes and role-aware navigation
    ├── data/
    │   ├── model/            # Shared domain/data models
    │   └── repository/       # Interfaces and implementations
    ├── features/
    │   ├── auth/             # Sign-in, registration, password reset
    │   ├── profile/          # User profile
    │   ├── schools/          # Institutions and study programs
    │   ├── activities/       # Feed, details, management, enrollments
    │   ├── forum/            # Questions, answers, voting, reports
    │   └── admin/            # User management and moderation
    └── ui/
        ├── theme/            # Colors, typography, shapes
        └── components/       # Reusable Compose components

docs/
├── DESIGN_SYSTEM.md         # Visual rules and design tokens
└── WORKFLOW.md              # Team development and PR workflow

AGENTS.md                    # Shared rules for AI coding assistants
README.md
```

### Core data entities

- **User:** Account, role, status, and institution membership.
- **School / Program:** Institution and its study programs.
- **PromoActivity:** Promotional event, schedule, location, capacity, and cost.
- **Enrollment:** A college student's participation in an activity.
- **Question / Answer:** Forum discussions and replies.
- **AnswerVote / Report:** Helpful-answer voting and moderation reports.

The final schema, security rules, and any supporting backend functions should be reviewed before implementation to prevent unauthorized updates and duplicate or over-capacity enrollments.

## UI and design guidelines

The app uses a shared **Material 3 design system** to keep screens consistent across independently developed features. All screens should reuse the same theme, typography, spacing tokens, cards, form fields, and navigation components.

See [`docs/DESIGN_SYSTEM.md`](docs/DESIGN_SYSTEM.md) for the proposed palette, components, layout rules, and screen states. Do not introduce arbitrary colors or duplicate shared components in individual features.

## Development workflow

This is a four-person student project, with work organized by **features and small tasks**, not by permanently assigned frontend/backend roles.

1. Choose an unblocked task from the shared tracker/Jira backlog.
2. Create a branch such as `feature/ACT-04-create-activity` from the agreed integration branch.
3. Read `AGENTS.md` and, for UI tasks, `docs/DESIGN_SYSTEM.md`.
4. Implement only the task's scope, including relevant tests and UI states.
5. Review the diff, run Gradle checks, and test the feature in Android Studio.
6. Open a pull request for peer review; merge only after approval.
7. Mark the task complete after the merged code is verified.

See [`docs/WORKFLOW.md`](docs/WORKFLOW.md) for detailed instructions. AI coding assistants (such as Codex) may help with implementation, but developers are responsible for reviewing generated code and validating behavior.

## Academic project

Created for the **Android Programming course, academic year 2026/2027**. The project also includes UML diagrams, data modeling, design mockups, testing, and written documentation as part of the coursework.

The application is an educational prototype; production deployment, institution onboarding, and advanced integrations are outside the initial scope.
