package rs.astasad.app.navigation

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rs.astasad.app.R
import rs.astasad.app.data.demo.DemoData
import rs.astasad.app.data.demo.FakeActivityRepository
import rs.astasad.app.data.demo.FakeEnrollmentRepository
import rs.astasad.app.data.demo.FakeSchoolRepository
import rs.astasad.app.data.demo.FakeProgramRepository
import rs.astasad.app.data.demo.FakeQuestionRepository
import rs.astasad.app.data.demo.FakeAnswerRepository
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityTimeSlot
import rs.astasad.app.data.model.ForumContentStatus
import rs.astasad.app.data.model.Question
import rs.astasad.app.data.model.Enrollment
import rs.astasad.app.data.model.EnrollmentStatus
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.AuthRepository
import rs.astasad.app.data.repository.ActivityCursor
import rs.astasad.app.data.repository.ActivityDetails
import rs.astasad.app.data.repository.ActivityFilter
import rs.astasad.app.data.repository.ActivityOrder
import rs.astasad.app.data.repository.ActivityPage
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.EnrollmentRepository
import rs.astasad.app.data.repository.EnrollmentCursor
import rs.astasad.app.data.repository.EnrollmentPage
import rs.astasad.app.data.repository.RosterPage
import rs.astasad.app.data.repository.QuestionCursor
import rs.astasad.app.data.repository.QuestionDetails
import rs.astasad.app.data.repository.QuestionPage
import rs.astasad.app.data.repository.QuestionRepository
import rs.astasad.app.data.repository.AdminUserAction
import rs.astasad.app.data.repository.AdminUserPage
import rs.astasad.app.data.repository.AdminUserRepository
import rs.astasad.app.data.repository.ManagedUser
import rs.astasad.app.data.repository.ManagedUserEdit
import rs.astasad.app.data.repository.ProfileObservation
import rs.astasad.app.data.repository.SessionProfileRepository
import rs.astasad.app.data.repository.SchoolRepository
import rs.astasad.app.data.repository.ProgramRepository
import rs.astasad.app.features.admin.CatalogArchiveViewModel
import rs.astasad.app.features.auth.AuthViewModel
import rs.astasad.app.features.forum.ForumViewModel
import rs.astasad.app.features.forum.QuestionDetailViewModel
import rs.astasad.app.ui.components.activitySchedule
import rs.astasad.app.features.auth.ProfileSessionViewModel
import rs.astasad.app.features.activities.ActivityCreateViewModel
import rs.astasad.app.features.activities.ActivityEditViewModel
import rs.astasad.app.features.activities.ActivityManagementViewModel
import rs.astasad.app.features.activities.ActivityFeedViewModel
import rs.astasad.app.features.activities.ActivityDetailViewModel
import rs.astasad.app.features.activities.MyEnrollmentsViewModel
import rs.astasad.app.features.activities.ParticipantManagementViewModel
import rs.astasad.app.ui.theme.AstaTheme

@RunWith(AndroidJUnit4::class)
class RoleNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val auth = FakeAuth()
    private val profiles = FakeProfiles()
    private val detailRequests = mutableListOf<String>()
    private val studentEnrollments = mutableMapOf<Pair<String, String>, Enrollment>()
    private val editedActivities = mutableMapOf<String, PromoActivity>()
    private var createdActivity: PromoActivity? = null
    private var pendingCancellation: CompletableDeferred<Unit>? = null
    private lateinit var authViewModel: AuthViewModel
    private lateinit var profileViewModel: ProfileSessionViewModel

    @After
    fun closeViewModels() {
        if (::authViewModel.isInitialized) authViewModel.viewModelScope.cancel()
        if (::profileViewModel.isInitialized) profileViewModel.viewModelScope.cancel()
    }

    @Test
    fun eachRestoredRoleGetsItsDashboardAndTheSharedTabs() {
        render()
        waitFor(R.string.auth_sign_in)
        for ((role, title) in listOf(
            UserRole.ADMIN to R.string.admin_dashboard_title,
            UserRole.PROFESSOR to R.string.professor_dashboard_title,
            UserRole.STUDENT to R.string.student_dashboard_title,
            UserRole.HIGHSCHOOL_STUDENT to R.string.high_school_dashboard_title
        )) {
            val profile = setProfile(role)
            auth.uid.value = profile.id
            waitFor(title)
            if (role == UserRole.ADMIN || role == UserRole.PROFESSOR) {
                node(R.string.activity_create_title).assertIsDisplayed()
                node(R.string.activity_manage_title).assertIsDisplayed()
            } else {
                node(R.string.activity_create_title).assertDoesNotExist()
                node(R.string.activity_manage_title).assertDoesNotExist()
            }
            node(R.string.nav_activities).performClick()
            val activity = DemoData.publishedActivities.first()
            openActivity(activity)
            if (role == UserRole.ADMIN || role == UserRole.PROFESSOR) {
                scrollTo(text(R.string.activity_detail_edit))
                node(R.string.activity_detail_edit).performClick()
                waitFor(R.string.activity_create_name)
                compose.onNodeWithContentDescription(text(R.string.nav_back)).performClick()
                waitFor(R.string.activity_detail_title)
            } else {
                node(R.string.activity_detail_edit).assertDoesNotExist()
            }
            compose.onNodeWithContentDescription(text(R.string.nav_back)).performClick()
            waitFor(R.string.nav_activities)
            node(R.string.nav_forum).performClick()
            waitFor(R.string.forum_title)
            if (role == UserRole.HIGHSCHOOL_STUDENT) {
                node(R.string.forum_create).performClick()
                waitFor(R.string.forum_question_title)
                compose.onNodeWithContentDescription(text(R.string.nav_back)).performClick()
                waitFor(R.string.forum_title)
            } else {
                node(R.string.forum_create).assertDoesNotExist()
            }
            node(R.string.nav_profile).performClick()
            waitFor(R.string.profile_title)
            node(R.string.auth_sign_out).performClick()
            waitFor(R.string.auth_sign_in)
            node(R.string.nav_profile).assertDoesNotExist()
        }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        if (compose.activityRule.scenario.state == Lifecycle.State.RESUMED) {
            node(R.string.profile_title).assertDoesNotExist()
        }
    }

    @Test
    fun liveRoleChangeResetsTheStackAndBanRemovesAllTabs() {
        val profile = setProfile(UserRole.ADMIN)
        auth.uid.value = profile.id
        render()
        waitFor(R.string.admin_dashboard_title)
        node(R.string.nav_forum).performClick()
        waitFor(R.string.forum_title)
        profiles.observation.value = ProfileObservation.Verified(profile.copy(role = UserRole.STUDENT))
        waitFor(R.string.student_dashboard_title)
        node(R.string.forum_title).assertDoesNotExist()
        node(R.string.nav_activities).performClick()
        openActivity(DemoData.publishedActivities.first())
        profiles.observation.value = ProfileObservation.Verified(profile.copy(status = AccountStatus.BANNED))
        waitFor(R.string.session_profile_banned)
        node(R.string.activity_detail_title).assertDoesNotExist()
        node(R.string.nav_dashboard).assertDoesNotExist()
        node(R.string.nav_activities).assertDoesNotExist()
        node(R.string.auth_sign_out).performClick()
        waitFor(R.string.auth_sign_in)
    }

    @Test
    fun backFromDetailsKeepsSearchAndScrollAndLogoutClosesDetails() {
        val profile = setProfile(UserRole.STUDENT)
        auth.uid.value = profile.id
        render()
        waitFor(R.string.student_dashboard_title)
        node(R.string.nav_activities).performClick()
        waitForText(DemoData.publishedActivities.first().title)
        compose.onNode(hasSetTextAction()).performTextInput("  ")
        waitFor(R.string.activities_reset_filters)
        val last = DemoData.publishedActivities.last()
        openActivity(last)
        compose.onNodeWithContentDescription(text(R.string.nav_back)).performClick()
        waitFor(R.string.nav_activities)
        compose.onNodeWithText(last.title).assertIsDisplayed()
        scrollTo(text(R.string.activities_reset_filters))
        node(R.string.activities_reset_filters).assertIsDisplayed()
        openActivity(last)
        auth.uid.value = null
        waitFor(R.string.auth_sign_in)
        node(R.string.activity_detail_title).assertDoesNotExist()
        node(R.string.nav_activities).assertDoesNotExist()
    }

    @Test
    fun studentDetailsShowSeparateTermsAndSharedEnrollment() {
        val profile = setProfile(UserRole.STUDENT)
        auth.uid.value = profile.id
        val original = DemoData.publishedActivities.first()
        val first = ActivityTimeSlot("first", original.startsAt, original.endsAt)
        val second = ActivityTimeSlot("second", first.endsAt.plusSeconds(3600), first.endsAt.plusSeconds(7200))
        val activity = original.copy(timeSlots = listOf(first, second), endsAt = second.endsAt)
        editedActivities[activity.id] = activity
        render()
        waitFor(R.string.student_dashboard_title)
        node(R.string.nav_activities).performClick()
        openActivity(activity)

        node(R.string.activity_slots_title).assertExists()
        for (term in activity.timeSlots) {
            val label = activitySchedule(term.startsAt, term.endsAt)
            scrollTo(label)
            compose.onNodeWithText(label).assertIsDisplayed()
        }
        scrollTo(text(R.string.activity_slots_shared))
        node(R.string.activity_slots_shared).assertIsDisplayed()
        node(R.string.activity_slots_edit).assertDoesNotExist()
    }

    @Test
    fun highSchoolQuestionPublicationReturnsToARefreshedForum() {
        val profile = setProfile(UserRole.HIGHSCHOOL_STUDENT)
        auth.uid.value = profile.id
        val demo = FakeQuestionRepository()
        var published: Question? = null
        val questions = object : QuestionRepository by demo {
            override suspend fun listQuestionPage(tag: String?, schoolId: String?, after: QuestionCursor?): QuestionPage =
                demo.listQuestionPage(tag, schoolId, after).let { it.copy(questions = listOfNotNull(published) + it.questions) }

            override suspend fun createQuestion(details: QuestionDetails): Question = Question(
                "new-question", profile.id, details.title, details.body, ForumContentStatus.PUBLISHED,
                Instant.EPOCH, Instant.EPOCH, details.schoolId, details.tags
            ).also { published = it }
        }
        render(questions)
        waitFor(R.string.high_school_dashboard_title)
        node(R.string.nav_forum).performClick()
        node(R.string.forum_create).performClick()
        waitFor(R.string.forum_question_title)
        enter(R.string.forum_question_title, "Kada je sledeći obilazak?")
        enter(R.string.forum_question_body, "Zanima me kako mogu da posetim školu.")
        scrollTo(text(R.string.forum_publish))
        node(R.string.forum_publish).performClick()
        waitFor(R.string.forum_published)
        scrollTo("Kada je sledeći obilazak?")
        compose.onNodeWithText("Kada je sledeći obilazak?").assertIsDisplayed()
    }

    @Test
    fun questionDetailsKeepSearchOnBackAndCloseOnLiveRoleChange() {
        val profile = setProfile(UserRole.STUDENT)
        auth.uid.value = profile.id
        render()
        waitFor(R.string.student_dashboard_title)
        node(R.string.nav_forum).performClick()
        waitFor(R.string.forum_title)
        val question = DemoData.publishedQuestions.first { it.acceptedAnswerId != null }
        val search = question.title.dropLast(1)
        enter(R.string.forum_search, search)
        val card = hasText(question.title) and hasClickAction()
        compose.onNode(hasScrollAction()).performScrollToNode(card)
        compose.onNode(card).performClick()
        waitFor(R.string.question_detail_title)
        scrollTo(question.body)
        compose.onNodeWithText(question.body).assertIsDisplayed()
        scrollTo(text(R.string.answer_accepted))
        node(R.string.answer_accepted).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.nav_back)).performClick()
        waitFor(R.string.forum_title)
        scrollTo(text(R.string.forum_search))
        compose.onNode(hasSetTextAction() and hasText(search)).assertExists()

        compose.onNode(hasScrollAction()).performScrollToNode(card)
        compose.onNode(card).performClick()
        waitFor(R.string.question_detail_title)
        profiles.observation.value = ProfileObservation.Verified(profile.copy(role = UserRole.HIGHSCHOOL_STUDENT))
        waitFor(R.string.high_school_dashboard_title)
        node(R.string.question_detail_title).assertDoesNotExist()
        node(R.string.answer_publish).assertDoesNotExist()
        node(R.string.nav_forum).performClick()
        waitFor(R.string.forum_title)
        compose.onNode(hasScrollAction()).performScrollToNode(card)
        compose.onNode(card).performClick()
        waitFor(R.string.question_detail_title)
        auth.uid.value = null
        waitFor(R.string.auth_sign_in)
        node(R.string.question_detail_title).assertDoesNotExist()
    }

    @Test
    fun adminPublicationOpensTheCreatedDetailAndBackSkipsTheForm() {
        val profile = setProfile(UserRole.ADMIN)
        auth.uid.value = profile.id
        render()
        waitFor(R.string.admin_dashboard_title)
        node(R.string.activity_create_title).performClick()
        waitFor(R.string.activity_create_name)
        enter(R.string.activity_create_name, "Nova test radionica")
        enter(R.string.activity_create_description, "Novi opis za objavu")
        val typePicker = text(R.string.activity_create_choose, text(R.string.activity_create_type))
        scrollTo(typePicker)
        compose.onNodeWithText(typePicker).performClick()
        node(R.string.activity_type_workshop).performClick()
        val schoolPicker = text(R.string.activity_create_choose, text(R.string.activity_detail_school))
        scrollTo(schoolPicker)
        compose.onNodeWithText(schoolPicker).performClick()
        val chosen = DemoData.schools.minBy { it.name }
        compose.onNodeWithText(text(R.string.activity_create_school_option, chosen.name, chosen.city)).performClick()
        enter(R.string.activity_create_start, "12.12.2026. 10:00")
        enter(R.string.activity_create_end, "12.12.2026. 11:00")
        enter(R.string.activity_detail_location, "Test sala")
        enter(R.string.activity_detail_capacity, "20")
        enter(R.string.activity_create_cost, "0")
        scrollTo(text(R.string.activity_create_submit))
        node(R.string.activity_create_submit).performClick()
        waitFor(R.string.activity_detail_title)
        node(R.string.activity_create_success).assertIsDisplayed()
        waitForText("Nova test radionica")
        compose.runOnIdle {
            val created = checkNotNull(createdActivity)
            assertEquals(created.id, detailRequests.last())
            assertEquals(chosen.id, created.schoolId)
        }
        compose.onNodeWithContentDescription(text(R.string.nav_back)).performClick()
        waitFor(R.string.admin_dashboard_title)
        node(R.string.activity_create_name).assertDoesNotExist()
    }

    @Test
    fun professorSchoolIsReadOnlyAndBanClosesTheForm() {
        val profile = setProfile(UserRole.PROFESSOR)
        auth.uid.value = profile.id
        render()
        waitFor(R.string.professor_dashboard_title)
        node(R.string.activity_create_title).performClick()
        val schoolName = DemoData.schools.first { it.id == profile.schoolId }.name
        waitForText(schoolName)
        node(R.string.activity_create_school_lookup).assertDoesNotExist()
        profiles.observation.value = ProfileObservation.Verified(profile.copy(status = AccountStatus.BANNED))
        waitFor(R.string.session_profile_banned)
        node(R.string.activity_create_name).assertDoesNotExist()
        node(R.string.activity_create_title).assertDoesNotExist()
    }

    @Test
    fun missingAndInvalidProfilesKeepTheGraphClosed() {
        auth.uid.value = "restricted"
        profiles.observation.value = ProfileObservation.Missing
        render()
        waitFor(R.string.session_profile_missing)
        node(R.string.auth_retry).assertIsDisplayed()
        node(R.string.nav_dashboard).assertDoesNotExist()
        profiles.observation.value = ProfileObservation.Invalid
        waitFor(R.string.session_profile_invalid)
        node(R.string.nav_dashboard).assertDoesNotExist()
        node(R.string.auth_sign_out).performClick()
        waitFor(R.string.auth_sign_in)
    }

    @Test
    fun adminEditsCancelsAndRemovesFromManagement() {
        val profile = setProfile(UserRole.ADMIN)
        auth.uid.value = profile.id
        render()
        waitFor(R.string.admin_dashboard_title)
        node(R.string.activity_manage_title).performClick()
        val activity = DemoData.publishedActivities.maxBy { it.startsAt }
        openActivity(activity)
        openEdit()
        val title = text(R.string.activity_create_name)
        compose.onNode(hasSetTextAction() and hasText(title)).performTextReplacement("Izmenjena radionica")
        scrollTo(text(R.string.activity_edit_save))
        node(R.string.activity_edit_save).performClick()
        waitFor(R.string.activity_edit_success)
        waitForText("Izmenjena radionica")
        openEdit()
        scrollTo(text(R.string.activity_cancel_action))
        node(R.string.activity_cancel_action).performClick()
        node(R.string.activity_edit_keep).performClick()
        compose.runOnIdle { assertEquals(ActivityStatus.PUBLISHED, editedActivities.getValue(activity.id).status) }
        node(R.string.activity_cancel_action).performClick()
        node(R.string.activity_edit_confirm).performClick()
        waitFor(R.string.activity_cancelled_success)
        openActivity(editedActivities.getValue(activity.id))
        openEdit()
        node(R.string.activity_cancel_action).assertDoesNotExist()
        scrollTo(text(R.string.activity_remove_action))
        node(R.string.activity_remove_action).performClick()
        node(R.string.activity_edit_confirm).performClick()
        waitFor(R.string.activity_removed_success)
        openActivity(editedActivities.getValue(activity.id))
        node(R.string.activity_detail_edit).assertDoesNotExist()
    }

    private fun openEdit() {
        scrollTo(text(R.string.activity_detail_edit))
        node(R.string.activity_detail_edit).performClick()
        waitFor(R.string.activity_create_name)
    }

    @Test
    fun savedActivityEditRefreshesTheSharedFeed() {
        val admin = setProfile(UserRole.ADMIN)
        auth.uid.value = admin.id
        render()
        waitFor(R.string.admin_dashboard_title)
        node(R.string.nav_activities).performClick()
        val activity = DemoData.publishedActivities.first()
        val newTitle = "Ažurirani naslov aktivnosti"
        openActivity(activity)
        openEdit()
        val field = text(R.string.activity_create_name)
        compose.onNode(hasSetTextAction() and hasText(field)).performTextReplacement(newTitle)
        scrollTo(text(R.string.activity_edit_save))
        node(R.string.activity_edit_save).performClick()
        waitFor(R.string.activity_edit_success)
        compose.onNodeWithContentDescription(text(R.string.nav_back)).performClick()
        waitFor(R.string.nav_activities)
        scrollTo(newTitle)
        compose.onNodeWithText(newTitle).assertIsDisplayed()
    }

    @Test
    fun adminUserEditorClosesWhenTheLiveProfileLosesAdminRole() {
        val admin = setProfile(UserRole.ADMIN)
        auth.uid.value = admin.id
        render()
        waitFor(R.string.admin_dashboard_title)
        node(R.string.admin_users_title).performClick()
        waitFor(R.string.add_user_title)
        node(R.string.add_user_title).performClick()
        waitFor(R.string.add_user_name)
        profiles.observation.value = ProfileObservation.Verified(admin.copy(role = UserRole.STUDENT))
        waitFor(R.string.student_dashboard_title)
        node(R.string.add_user_name).assertDoesNotExist()
        node(R.string.admin_users_title).assertDoesNotExist()
        node(R.string.nav_profile).performClick()
        node(R.string.auth_sign_out).performClick()
        waitFor(R.string.auth_sign_in)
    }

    @Test
    fun studentEnrollmentRestoresOnReopenAndLogoutRemovesTheProtectedScreen() {
        val student = setProfile(UserRole.HIGHSCHOOL_STUDENT)
        auth.uid.value = student.id
        render()
        waitFor(R.string.high_school_dashboard_title)
        node(R.string.nav_activities).performClick()
        val activity = DemoData.publishedActivities.first().copy(reservedSeatCount = 0)
            .also { editedActivities[it.id] = it }
        openActivity(activity)
        waitFor(R.string.activity_enrollment_apply)
        scrollTo(text(R.string.activity_enrollment_apply))
        node(R.string.activity_enrollment_apply).performClick()
        waitFor(R.string.activity_enrollment_active)
        compose.onNodeWithContentDescription(text(R.string.nav_back)).performClick()
        openActivity(activity)
        waitFor(R.string.activity_enrollment_active)
        node(R.string.activity_enrollment_apply).assertDoesNotExist()
        auth.uid.value = null
        waitFor(R.string.auth_sign_in)
        node(R.string.activity_enrollment_active).assertDoesNotExist()
    }

    @Test
    fun myEnrollmentsOpensDetailsConfirmsCancellationAndRefreshesOnBack() {
        val student = setProfile(UserRole.STUDENT)
        auth.uid.value = student.id
        val activity = DemoData.publishedActivities.first().copy(reservedSeatCount = 0)
            .also { editedActivities[it.id] = it }
        studentEnrollments[student.id to activity.id] = Enrollment(
            "fixture-own", activity.id, student.id, EnrollmentStatus.ACTIVE, Instant.EPOCH, Instant.EPOCH
        )
        val cancellation = CompletableDeferred<Unit>()
        pendingCancellation = cancellation
        render()
        waitFor(R.string.student_dashboard_title)
        node(R.string.nav_profile).performClick()
        node(R.string.my_enrollments_title).performClick()
        waitForText(activity.title)
        scrollTo(text(R.string.enrollment_open_detail))
        node(R.string.enrollment_open_detail).performClick()
        waitFor(R.string.enrollment_cancel)
        node(R.string.enrollment_complete).assertDoesNotExist()
        scrollTo(text(R.string.enrollment_cancel))
        node(R.string.enrollment_cancel).performClick()
        node(R.string.activity_edit_confirm).assertIsNotEnabled()
        val reason = text(R.string.enrollment_cancel_reason)
        compose.onNode(hasSetTextAction() and hasText(reason)).performTextInput("Promena rasporeda")
        node(R.string.activity_edit_confirm).performClick()
        waitFor(R.string.activity_enrollment_submitting)
        compose.onNodeWithContentDescription(text(R.string.nav_back)).assertDoesNotExist()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        node(R.string.activity_detail_title).assertExists()
        cancellation.complete(Unit)
        waitFor(R.string.activity_enrollment_cancelled)
        compose.onNodeWithContentDescription(text(R.string.nav_back)).performClick()
        waitFor(R.string.activity_enrollment_cancelled)
        auth.uid.value = null
        waitFor(R.string.auth_sign_in)
        node(R.string.activity_enrollment_cancelled).assertDoesNotExist()
    }

    @Test
    fun professorOpensOwnRosterAndLiveRoleChangeClosesIt() {
        val professor = setProfile(UserRole.PROFESSOR)
        auth.uid.value = professor.id
        render()
        waitFor(R.string.professor_dashboard_title)
        node(R.string.nav_activities).performClick()
        val other = DemoData.publishedActivities.first { it.schoolId != professor.schoolId }
        openActivity(other)
        node(R.string.roster_title).assertDoesNotExist()
        compose.onNodeWithContentDescription(text(R.string.nav_back)).performClick()
        val own = DemoData.publishedActivities.first { it.schoolId == professor.schoolId }
        openActivity(own)
        scrollTo(text(R.string.roster_title))
        node(R.string.roster_title).performClick()
        waitFor(R.string.roster_empty)
        profiles.observation.value = ProfileObservation.Verified(professor.copy(role = UserRole.STUDENT))
        waitFor(R.string.student_dashboard_title)
        node(R.string.roster_title).assertDoesNotExist()
    }

    @Test
    fun adminArchivesProgramAndSchoolOnlyAfterConfirmation() {
        val admin = setProfile(UserRole.ADMIN)
        auth.uid.value = admin.id
        val school = DemoData.schools.first()
        var program = DemoData.programs.first { it.schoolId == school.id }
        val archived = mutableListOf<String>()
        val schools = object : SchoolRepository by FakeSchoolRepository() {
            override suspend fun listSchools() = listOf(school).filterNot { it.id in archived }
            override suspend fun deleteSchool(schoolId: String) { archived.add(schoolId) }
        }
        val programs = object : ProgramRepository by FakeProgramRepository() {
            override suspend fun listPrograms(schoolId: String) = listOf(program).filterNot { it.id in archived }
            override suspend fun deleteProgram(programId: String) { archived.add(programId) }
            override suspend fun updateProgram(programId: String, title: String, description: String) {
                check(programId == program.id)
                program = program.copy(title = title, description = description)
            }
        }
        render(catalog = { CatalogArchiveViewModel(schools, programs) })
        waitFor(R.string.admin_dashboard_title)
        node(R.string.catalog_archive_title).performClick()
        waitForText(school.name)
        node(R.string.catalog_archive_show_programs).performClick()
        waitForText(program.title)
        node(R.string.catalog_editor_edit).performClick()
        val label = text(R.string.catalog_editor_name)
        compose.onNode(hasSetTextAction() and hasText(label)).performTextReplacement("Izmenjen smer")
        node(R.string.catalog_editor_save).performClick()
        waitForText("Izmenjen smer")
        waitFor(R.string.catalog_editor_saved)
        node(R.string.catalog_archive_program).performClick()
        waitFor(R.string.catalog_archive_confirm_title)
        compose.runOnIdle { assertEquals(emptyList<String>(), archived) }
        node(R.string.activity_edit_keep).performClick()
        waitForText(program.title)
        node(R.string.catalog_archive_program).performClick()
        node(R.string.catalog_archive_confirm).performClick()
        waitFor(R.string.catalog_archive_success)
        compose.runOnIdle { assertEquals(listOf(program.id), archived) }
        node(R.string.catalog_archive_show_schools).performClick()
        waitForText(school.name)
        node(R.string.catalog_archive_school).performClick()
        node(R.string.catalog_archive_confirm).performClick()
        waitFor(R.string.catalog_archive_success)
        compose.runOnIdle { assertEquals(listOf(program.id, school.id), archived) }
        profiles.observation.value = ProfileObservation.Verified(admin.copy(role = UserRole.STUDENT))
        waitFor(R.string.student_dashboard_title)
        node(R.string.catalog_archive_title).assertDoesNotExist()
    }

    private fun render(
        questions: QuestionRepository = FakeQuestionRepository(),
        catalog: (() -> CatalogArchiveViewModel)? = null
    ) {
        compose.runOnUiThread {
            authViewModel = AuthViewModel(auth)
            profileViewModel = ProfileSessionViewModel(authViewModel.session, profiles)
        }
        val fake = FakeActivityRepository()
        val activities = object : ActivityRepository by fake {
            override suspend fun getActivity(activityId: String): PromoActivity? {
                detailRequests += activityId
                val activity = editedActivities[activityId] ?: createdActivity?.takeIf { it.id == activityId }
                    ?: fake.getActivity(activityId) ?: return null
                val addedSeats = studentEnrollments.values.count { it.activityId == activityId && it.status == EnrollmentStatus.ACTIVE }
                return activity.copy(reservedSeatCount = activity.reservedSeatCount?.plus(addedSeats))
            }
            override suspend fun listActivityPage(
                filter: ActivityFilter, order: ActivityOrder, after: ActivityCursor?
            ): ActivityPage {
                val page = fake.listActivityPage(filter, order, after)
                if (editedActivities.isEmpty() || after != null) return page
                val updated = editedActivities.values.filter {
                    it.status == filter.status && (filter.schoolId == null || it.schoolId == filter.schoolId)
                }
                return page.copy(activities = page.activities.filterNot { it.id in editedActivities } + updated)
            }
            override suspend fun updateActivity(activityId: String, details: ActivityDetails, expectedUpdatedAt: Instant?) {
                val current = checkNotNull(getActivity(activityId))
                editedActivities[activityId] = current.copy(title = details.title, updatedAt = current.updatedAt.plusSeconds(1))
            }
            override suspend fun cancelActivity(activityId: String, expectedUpdatedAt: Instant?) {
                val current = checkNotNull(getActivity(activityId))
                editedActivities[activityId] = current.copy(status = ActivityStatus.CANCELLED, updatedAt = current.updatedAt.plusSeconds(1))
            }
            override suspend fun removeActivity(activityId: String, expectedUpdatedAt: Instant?) {
                val current = checkNotNull(getActivity(activityId))
                editedActivities[activityId] = current.copy(status = ActivityStatus.REMOVED, updatedAt = current.updatedAt.plusSeconds(1))
            }
            override suspend fun createActivity(details: ActivityDetails, targetSchoolId: String?): PromoActivity {
                val viewer = (profiles.observation.value as ProfileObservation.Verified).profile
                return PromoActivity(
                    id = "fixture-created", schoolId = targetSchoolId ?: checkNotNull(viewer.schoolId),
                    authorId = viewer.id, title = details.title, description = details.description, type = details.type,
                    startsAt = details.startsAt, endsAt = details.endsAt, location = details.location,
                    capacity = details.capacity, costMinorUnits = details.costMinorUnits, status = ActivityStatus.PUBLISHED,
                    createdAt = Instant.EPOCH, updatedAt = Instant.EPOCH, reservedSeatCount = 0
                ).also { createdActivity = it }
            }
        }
        val schools = FakeSchoolRepository()
        val feedFactory = viewModelFactory {
            initializer { ActivityFeedViewModel(activities, schools) }
        }
        compose.setContent {
            AstaTheme {
                AstaNavHost(
                    authViewModel, profileViewModel, feedFactory,
                    createActivityDetail = { id, viewer ->
                        ActivityDetailViewModel(
                            id, viewer, activities, schools, ownEnrollments(viewer),
                            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)
                        )
                    },
                    createActivityForm = { viewer -> ActivityCreateViewModel(viewer, activities, schools) },
                    editActivityForm = { id, viewer -> ActivityEditViewModel(id, viewer, activities, schools) },
                    manageActivities = { viewer, status -> ActivityManagementViewModel(viewer, status, activities, schools) },
                    createForum = { viewer -> ForumViewModel(viewer, questions, schools) },
                    createQuestionDetail = { id, viewer ->
                        QuestionDetailViewModel(id, viewer, questions, FakeAnswerRepository(), schools)
                    },
                    adminUsers = AdminUserTools(FakeAdminUsers(), schools),
                    createCatalogArchive = catalog,
                    createMyEnrollments = { viewer ->
                        MyEnrollmentsViewModel(viewer, ownEnrollments(viewer), activities, schools)
                    },
                    createRoster = { id, viewer ->
                        ParticipantManagementViewModel(id, viewer, activities, ownEnrollments(viewer), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))
                    }
                )
            }
        }
    }

    private fun ownEnrollments(viewer: UserProfile): EnrollmentRepository =
        object : EnrollmentRepository by FakeEnrollmentRepository(viewer.id) {
            override suspend fun getOwnEnrollment(activityId: String) = studentEnrollments[viewer.id to activityId]
            override suspend fun listParticipantPage(activityId: String, after: EnrollmentCursor?) =
                RosterPage(emptyList())
            override suspend fun listOwnEnrollmentPage(after: EnrollmentCursor?) =
                EnrollmentPage(studentEnrollments.values.filter { it.studentId == viewer.id })

            override suspend fun applyToActivity(activityId: String) = Enrollment(
                "fixture-enrollment", activityId, viewer.id, EnrollmentStatus.ACTIVE, Instant.EPOCH, Instant.EPOCH
            ).also { studentEnrollments[viewer.id to activityId] = it }

            override suspend fun cancelOwnEnrollment(activityId: String, reason: String, revision: Instant) {
                pendingCancellation?.await()
                val key = viewer.id to activityId
                val record = studentEnrollments.getValue(key)
                assertEquals(record.updatedAt, revision)
                studentEnrollments[key] = record.copy(
                    status = EnrollmentStatus.CANCELLED, cancellationReason = reason, updatedAt = revision.plusSeconds(1)
                )
            }
        }

    private fun setProfile(role: UserRole): UserProfile {
        val profile = UserProfile(
            id = "fixture-${role.name}",
            displayName = "Demo",
            email = "demo@example.invalid",
            role = role,
            status = AccountStatus.ACTIVE,
            createdAt = Instant.EPOCH,
            schoolId = if (role == UserRole.PROFESSOR) DemoData.publishedActivities.first().schoolId else null
        )
        profiles.observation.value = ProfileObservation.Verified(profile)
        return profile
    }

    private fun text(stringId: Int, vararg arguments: Any) =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(stringId, *arguments)

    private fun node(stringId: Int) = compose.onNodeWithText(text(stringId))

    private fun waitFor(stringId: Int) = waitForText(text(stringId))

    private fun waitForText(label: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun scrollTo(label: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(label))
    }

    private fun enter(labelId: Int, value: String) {
        val label = text(labelId)
        scrollTo(label)
        compose.onNode(hasSetTextAction() and hasText(label)).performTextInput(value)
    }

    private fun openActivity(activity: PromoActivity) {
        scrollTo(activity.title)
        compose.onNodeWithText(activity.title).performClick()
        waitFor(R.string.activity_detail_title)
        waitForText(activity.description)
        compose.runOnIdle { assertEquals(activity.id, detailRequests.last()) }
    }

    private class FakeAuth : AuthRepository {
        val uid = MutableStateFlow<String?>(null)
        override fun observeSession() = uid
        override suspend fun signOut() { uid.value = null }
        override suspend fun signIn(email: String, password: String) = error("Fixture supplies Auth state")
        override suspend fun sendPasswordReset(email: String) = error("Outside ID-03")
        override suspend fun registerHighSchoolStudent(displayName: String, email: String, password: String) =
            error("Outside ID-03")
    }

    private class FakeAdminUsers : AdminUserRepository {
        override suspend fun listPage(afterUid: String?) = AdminUserPage(emptyList(), null)
        override suspend fun getUser(uid: String): ManagedUser? = null
        override suspend fun create(email: String, displayName: String, role: UserRole, schoolId: String?): String =
            error("This test exercises navigation")
        override suspend fun update(user: ManagedUser, edit: ManagedUserEdit): Unit = error("Read-only")
        override suspend fun changeStatus(user: ManagedUser, action: AdminUserAction): Unit = error("Read-only")
        override suspend fun sendOnboarding(user: ManagedUser): Unit = error("Read-only")
    }

    private class FakeProfiles : SessionProfileRepository {
        val observation = MutableStateFlow<ProfileObservation>(ProfileObservation.Unverified)
        override fun observeOwnProfile() = observation
    }
}
