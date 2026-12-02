package rs.astasad.app.features.activities

import androidx.lifecycle.viewModelScope
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import rs.astasad.app.R
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.School
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.ActivityCursor
import rs.astasad.app.data.repository.ActivityDetails
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.ActivityFilter
import rs.astasad.app.data.repository.ActivityOrder
import rs.astasad.app.data.repository.ActivityPage
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.SchoolDetails
import rs.astasad.app.data.repository.SchoolRepository
import rs.astasad.app.ui.components.activitySchedule

@OptIn(ExperimentalCoroutinesApi::class)
class ActivityDetailViewModelTest {
    private val now = Instant.parse("2026-12-08T08:00:00Z")
    private val start = now.plusSeconds(3600)
    private val activity = PromoActivity(
        "activity-42", "school-a", "professor", "Radionica", "Ceo opis radionice", ActivityType.WORKSHOP,
        start, start.plusSeconds(7200), "Laboratorija", 12, 123456, ActivityStatus.PUBLISHED,
        Instant.EPOCH, Instant.EPOCH, reservedSeatCount = 4
    )
    private val activityIds = mutableListOf<String>()
    private val schoolIds = mutableListOf<String>()
    private val viewModels = mutableListOf<ActivityDetailViewModel>()
    private var fetch: suspend (String) -> PromoActivity? = { activity }
    private var lookup: suspend (String) -> School? =
        { School(it, "Akademija", "Grad", "Opis", Instant.EPOCH, Instant.EPOCH) }

    @Before fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }

    @After
    fun tearDown() {
        viewModels.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    @Test
    fun loadsRequestedIdAndDisplaysOnlyAuthorizedOrganizerInformation() = runTest {
        val response = CompletableDeferred<PromoActivity>()
        fetch = { response.await() }
        val detail = start(viewer(UserRole.PROFESSOR, id = "professor"))
        runCurrent()
        assertEquals(listOf(activity.id), activityIds)
        assertEquals(ActivityDetailState.Loading, detail.state.value)
        assertTrue(schoolIds.isEmpty())
        response.complete(activity)
        runCurrent()
        val content = detail.content()
        assertEquals(activity, content.activity)
        assertEquals("Akademija", content.schoolName)
        assertEquals("Osoba", content.organizerName)
        assertEquals(listOf("school-a"), schoolIds)
        val student = start(viewer(UserRole.STUDENT))
        runCurrent()
        assertNull(student.content().organizerName)
    }

    @Test
    fun missingDeniedAndFailedReadsAreHandledAndRetryUsesSameId() = runTest {
        fetch = { null }
        val detail = start()
        runCurrent()
        assertEquals(ActivityDetailState.NotFound, detail.state.value)
        fetch = { throw ActivityFailure(ActivityFailure.Reason.PERMISSION_DENIED) }
        detail.retry()
        runCurrent()
        assertEquals(ActivityDetailState.Error(R.string.activity_detail_error_access), detail.state.value)
        fetch = { throw ActivityFailure(ActivityFailure.Reason.UNAVAILABLE) }
        detail.retry()
        runCurrent()
        assertEquals(ActivityDetailState.Error(R.string.activity_detail_error_network), detail.state.value)
        fetch = { activity }
        lookup = { error("School unavailable") }
        detail.retry()
        runCurrent()
        assertEquals(List(4) { activity.id }, activityIds)
        assertNull(detail.content().schoolName)
    }

    @Test
    fun detailTimeoutEndsLoadingAndSlowSchoolLookupDoesNotHideActivity() = runTest {
        fetch = { awaitCancellation() }
        val detail = start()
        advanceTimeBy(15_001)
        assertEquals(ActivityDetailState.Error(R.string.activity_detail_error_network), detail.state.value)
        fetch = { activity }
        lookup = { awaitCancellation() }
        detail.retry()
        advanceTimeBy(5_001)
        assertNull(detail.content().schoolName)
    }

    @Test
    fun editEligibilityIsLimitedByRoleSchoolAndTerminalStatus() = runTest {
        for ((profile, expected) in listOf(
            viewer(UserRole.ADMIN) to true,
            viewer(UserRole.PROFESSOR) to true,
            viewer(UserRole.PROFESSOR, school = "school-b") to false,
            viewer(UserRole.STUDENT) to false,
            viewer(UserRole.HIGHSCHOOL_STUDENT) to false
        )) {
            val detail = start(profile)
            runCurrent()
            assertEquals(profile.role.name, expected, detail.content().canEdit)
        }
        fetch = { activity.copy(status = ActivityStatus.REMOVED) }
        val archived = start(viewer(UserRole.ADMIN))
        runCurrent()
        assertFalse(archived.content().canEdit)
    }

    @Test
    fun unpublishedRowsNeverReachUnauthorizedProfilesEvenIfRepositoryReturnsThem() = runTest {
        fetch = { activity.copy(status = ActivityStatus.CANCELLED) }
        for (profile in listOf(viewer(UserRole.STUDENT), viewer(UserRole.HIGHSCHOOL_STUDENT),
            viewer(UserRole.PROFESSOR, school = "school-b"))) {
            val detail = start(profile)
            runCurrent()
            assertEquals(ActivityDetailState.Error(R.string.activity_detail_error_access), detail.state.value)
        }
        assertTrue(schoolIds.isEmpty())
        val allowed = start(viewer(UserRole.PROFESSOR))
        runCurrent()
        assertTrue(allowed.content().canEdit)
        val beforeBan = activityIds.size
        val banned = start(viewer(UserRole.ADMIN).copy(status = AccountStatus.BANNED))
        runCurrent()
        assertEquals(ActivityDetailState.Error(R.string.activity_detail_error_access), banned.state.value)
        assertEquals(beforeBan, activityIds.size)
    }

    @Test
    fun enrollmentHintAndSeatCountsDistinguishOpenFullUnknownAndClosed() = runTest {
        suspend fun read(row: PromoActivity): ActivityDetailContent {
            fetch = { row }
            val detail = start(viewer(UserRole.STUDENT))
            runCurrent()
            return detail.content()
        }
        val open = read(activity)
        assertEquals(4, open.reservations)
        assertEquals(8, open.unreservedSeats)
        assertEquals(R.string.activity_detail_enrollment_open, open.enrollmentMessageId)
        val full = read(activity.copy(reservedSeatCount = 12))
        assertEquals(0, full.unreservedSeats)
        assertEquals(R.string.activity_full, full.enrollmentMessageId)
        for (invalid in listOf(null, 13, -1)) {
            val unknown = read(activity.copy(reservedSeatCount = invalid))
            assertNull(unknown.unreservedSeats)
            assertNull(unknown.reservations)
            assertEquals(R.string.activity_detail_enrollment_unknown, unknown.enrollmentMessageId)
        }
        assertEquals(R.string.activity_detail_enrollment_closed, read(activity.copy(startsAt = now)).enrollmentMessageId)
        val highschool = start(viewer(UserRole.HIGHSCHOOL_STUDENT))
        runCurrent()
        assertNull(highschool.content().enrollmentMessageId)
    }

    @Test
    fun costAndScheduleUseSerbianFormatting() {
        assertEquals("1.234,56", activityPriceAmount(activity.costMinorUnits))
        assertEquals("0,01", activityPriceAmount(1))
        assertEquals("8. 12. 2026. u 10:00 – 12:00", activitySchedule(activity.startsAt, activity.endsAt))
    }

    private fun ActivityDetailViewModel.content() = (state.value as ActivityDetailState.Content).details

    private fun viewer(role: UserRole, id: String = "viewer", school: String = "school-a") =
        UserProfile(id, "Osoba", "private@example.invalid", role, AccountStatus.ACTIVE, Instant.EPOCH, school)

    private fun start(viewer: UserProfile = viewer(UserRole.STUDENT)): ActivityDetailViewModel =
        ActivityDetailViewModel(activity.id, viewer, activities, schools, Clock.fixed(now, ZoneOffset.UTC)).also(viewModels::add)

    private val activities = object : ActivityRepository {
        override suspend fun getActivity(activityId: String): PromoActivity? {
            activityIds += activityId
            return fetch(activityId)
        }
        override suspend fun listActivities(filter: ActivityFilter): List<PromoActivity> = error("Detail uses one ID")
        override suspend fun listActivityPage(filter: ActivityFilter, order: ActivityOrder, after: ActivityCursor?): ActivityPage =
            error("Detail uses one ID")
        override suspend fun createActivity(details: ActivityDetails, targetSchoolId: String?): PromoActivity = error("Read-only")
        override suspend fun updateActivity(activityId: String, details: ActivityDetails, expectedUpdatedAt: Instant?): Unit = error("Read-only")
        override suspend fun cancelActivity(activityId: String, expectedUpdatedAt: Instant?): Unit = error("Read-only")
        override suspend fun removeActivity(activityId: String, expectedUpdatedAt: Instant?): Unit = error("Read-only")
    }

    private val schools = object : SchoolRepository {
        override suspend fun getSchool(schoolId: String): School? {
            schoolIds += schoolId
            return lookup(schoolId)
        }
        override suspend fun listSchools(): List<School> = error("Detail uses one ID")
        override suspend fun createSchool(details: SchoolDetails): School = error("Read-only")
        override suspend fun updateSchool(schoolId: String, details: SchoolDetails): Unit = error("Read-only")
        override suspend fun deleteSchool(schoolId: String): Unit = error("Read-only")
    }
}
