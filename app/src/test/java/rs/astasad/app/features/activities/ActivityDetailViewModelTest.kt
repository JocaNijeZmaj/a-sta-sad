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
import rs.astasad.app.data.demo.FakeEnrollmentRepository
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.Enrollment
import rs.astasad.app.data.model.EnrollmentStatus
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
import rs.astasad.app.data.repository.EnrollmentFailure
import rs.astasad.app.data.repository.EnrollmentCursor
import rs.astasad.app.data.repository.EnrollmentPage
import rs.astasad.app.data.repository.EnrollmentFailure.Reason
import rs.astasad.app.data.repository.EnrollmentRepository
import rs.astasad.app.data.repository.firebase.enrollmentFailureReason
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
    private var own: suspend (String) -> Enrollment? = { null }
    private var apply: suspend (String) -> Enrollment = { error("Expected read-only operation") }
    private var cancelMutation: suspend (String, Instant) -> Unit = { _, _ -> error("Unexpected cancellation") }
    private var completeMutation: suspend (String?, Instant) -> Unit = { _, _ -> error("Unexpected completion") }
    private var listPage: suspend (EnrollmentCursor?) -> EnrollmentPage = { EnrollmentPage(emptyList()) }
    private var enrollmentAvailable = true
    private var writeCount = 0
    private var readCount = 0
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
        assertTrue(open.enrollment?.canApply == true)
        val full = read(activity.copy(reservedSeatCount = 12))
        assertEquals(0, full.unreservedSeats)
        assertEquals(R.string.activity_full, full.enrollment?.messageId)
        for (invalid in listOf(null, 13, -1)) {
            val unknown = read(activity.copy(reservedSeatCount = invalid))
            assertNull(unknown.unreservedSeats)
            assertNull(unknown.reservations)
            assertEquals(R.string.activity_detail_enrollment_unknown, unknown.enrollment?.messageId)
        }
        assertEquals(R.string.activity_detail_enrollment_closed, read(activity.copy(startsAt = now)).enrollment?.messageId)
        assertEquals(
            R.string.activity_detail_enrollment_closed,
            read(activity.copy(startsAt = now.minusSeconds(120), endsAt = now.minusSeconds(60))).enrollment?.messageId
        )
        fetch = { activity }
        val highschool = start(viewer(UserRole.HIGHSCHOOL_STUDENT))
        runCurrent()
        assertTrue(highschool.content().enrollment?.canApply == true)
    }

    @Test
    fun bothEligibleRolesEnrollOnceAndRefreshRemainingCapacity() = runTest {
        for (role in listOf(UserRole.STUDENT, UserRole.HIGHSCHOOL_STUDENT)) {
            fetch = { activity }
            val model = start(viewer(role))
            runCurrent()
            assertTrue(model.content().enrollment?.canApply == true)
            val pending = CompletableDeferred<Enrollment>()
            apply = { pending.await() }
            val previousWrites = writeCount
            model.enroll()
            model.enroll()
            runCurrent()
            assertTrue(model.content().enrollment?.submitting == true)
            assertFalse(model.content().enrollment?.canApply == true)
            assertEquals(previousWrites + 1, writeCount)
            fetch = { activity.copy(reservedSeatCount = 5) }
            pending.complete(record())
            runCurrent()
            assertEquals(7, model.content().unreservedSeats)
            assertEquals(record(), model.content().enrollment?.record)
            assertEquals(R.string.activity_enrollment_active, model.content().enrollment?.messageId)
            model.enroll()
            runCurrent()
            assertEquals(previousWrites + 1, writeCount)
        }
    }

    @Test
    fun restoredEnrollmentDisablesWriteAndManagersNeverQueryEnrollment() = runTest {
        for (role in listOf(UserRole.ADMIN, UserRole.PROFESSOR)) {
            val manager = start(viewer(role))
            runCurrent()
            manager.enroll()
            assertNull(manager.content().enrollment)
        }
        assertEquals(0, readCount)
        assertEquals(0, writeCount)
        own = { record() }
        val reopened = start()
        runCurrent()
        assertEquals(R.string.activity_enrollment_active, reopened.content().enrollment?.messageId)
        assertFalse(reopened.content().enrollment?.canApply == true)
    }

    @Test
    fun uncertainWriteChecksServerAndRequiresExplicitRecheckBeforeAnotherWrite() = runTest {
        val detail = start()
        runCurrent()
        apply = { awaitCancellation() }
        detail.enroll()
        advanceTimeBy(25_001)
        assertEquals(2, readCount)
        assertEquals(R.string.activity_enrollment_uncertain, detail.content().enrollment?.errorId)
        detail.enroll()
        runCurrent()
        assertEquals(1, writeCount)
        assertTrue(detail.content().enrollment?.canCheck == true)
        own = { record() }
        fetch = { activity.copy(reservedSeatCount = 5) }
        detail.checkEnrollment()
        runCurrent()
        assertEquals(R.string.activity_enrollment_active, detail.content().enrollment?.messageId)
        assertEquals(7, detail.content().unreservedSeats)
        assertEquals(1, writeCount)
    }

    @Test
    fun duplicateOrUnknownWriteRecoversAnActiveRecordWithoutResubmitting() = runTest {
        for (reason in listOf(Reason.ALREADY_ENROLLED, Reason.OUTCOME_UNKNOWN)) {
            own = { null }
            fetch = { activity }
            val model = start()
            runCurrent()
            apply = {
                own = { record() }
                fetch = { activity.copy(reservedSeatCount = 5) }
                throw EnrollmentFailure(reason)
            }
            val previousWrites = writeCount
            model.enroll()
            runCurrent()
            assertEquals(previousWrites + 1, writeCount)
            assertEquals(R.string.activity_enrollment_active, model.content().enrollment?.messageId)
            assertEquals(7, model.content().unreservedSeats)
            assertNull(model.content().enrollment?.errorId)
        }
    }

    @Test
    fun networkAndPermissionErrorsDoNotEnableWriteAndReleaseShowsUnavailable() = runTest {
        own = { throw EnrollmentFailure(Reason.NETWORK) }
        val detail = start()
        runCurrent()
        assertEquals(R.string.activity_enrollment_network, detail.content().enrollment?.errorId)
        assertFalse(detail.content().enrollment?.canApply == true)
        own = { null }
        detail.checkEnrollment()
        runCurrent()
        assertTrue(detail.content().enrollment?.canApply == true)
        apply = { throw EnrollmentFailure(Reason.ACCESS) }
        detail.enroll()
        runCurrent()
        assertEquals(R.string.activity_enrollment_access, detail.content().enrollment?.errorId)

        enrollmentAvailable = false
        val readsBefore = readCount
        val release = start()
        runCurrent()
        assertEquals(R.string.activity_enrollment_unavailable, release.content().enrollment?.errorId)
        assertEquals(readsBefore, readCount)
    }

    @Test
    fun confirmedEnrollmentKeepsConfirmationWhenCapacityRefreshFails() = runTest {
        val model = start()
        runCurrent()
        apply = { record() }
        fetch = { throw ActivityFailure(ActivityFailure.Reason.UNAVAILABLE) }
        model.enroll()
        runCurrent()
        assertEquals(R.string.activity_enrollment_active, model.content().enrollment?.messageId)
        assertEquals(R.string.activity_enrollment_capacity_refresh, model.content().enrollment?.errorId)
        assertNull(model.content().unreservedSeats)
        assertFalse(model.content().enrollment?.canApply == true)
    }

    @Test
    fun callableErrorsDistinguishBusinessRejectionFromUnknownMutationResults() {
        assertEquals(Reason.FULL, enrollmentFailureReason("RESOURCE_EXHAUSTED", "ACTIVITY_FULL", 429, true))
        assertEquals(Reason.ACCESS, enrollmentFailureReason("PERMISSION_DENIED", null, 403, true))
        assertEquals(Reason.OUTCOME_UNKNOWN, enrollmentFailureReason("UNAVAILABLE", null, 0, true))
        assertEquals(Reason.NETWORK, enrollmentFailureReason("UNAVAILABLE", null, 0, false))
    }

    @Test
    fun cancellationRequiresReasonUsesObservedRevisionAndRefreshesSeatsOnlyOnce() = runTest {
        val original = record()
        own = { original }
        val model = start()
        runCurrent()
        val attempts = mutableListOf<Pair<String, Instant>>()
        val pending = CompletableDeferred<Unit>()
        cancelMutation = { note, revision ->
            attempts += note to revision
            pending.await()
            own = { original.copy(status = EnrollmentStatus.CANCELLED, cancellationReason = note, updatedAt = now.plusSeconds(4)) }
            fetch = { activity.copy(reservedSeatCount = 3) }
        }
        model.changeEnrollment(OwnEnrollmentAction.CANCEL, "  ")
        model.changeEnrollment(OwnEnrollmentAction.CANCEL, " Izmenjen raspored ")
        model.changeEnrollment(OwnEnrollmentAction.CANCEL, "Duplikat")
        runCurrent()
        assertEquals(listOf("Izmenjen raspored" to original.updatedAt), attempts)
        assertTrue(model.content().enrollment?.busy == true)
        assertTrue(model.content().enrollment?.submitting == true)
        assertEquals(EnrollmentStatus.CANCELLED, model.content().enrollment?.pendingStatus)
        pending.complete(Unit)
        runCurrent()
        val content = model.content()
        assertEquals(9, content.unreservedSeats)
        assertEquals(R.string.activity_enrollment_cancelled, content.enrollment?.messageId)
        assertEquals("Izmenjen raspored", content.enrollment?.record?.cancellationReason)
        assertEquals(original.createdAt, content.enrollment?.record?.createdAt)
        assertFalse(content.enrollment?.canCancel == true)
        assertFalse(content.enrollment?.submitting == true)
        model.changeEnrollment(OwnEnrollmentAction.CANCEL, "Duplikat")
        assertEquals(1, attempts.size)
    }

    @Test
    fun completionClosesBeforeEndAndAcceptsAnOptionalNoteAtTheBoundary() = runTest {
        val original = record()
        own = { original }
        val early = start()
        runCurrent()
        assertFalse(early.content().enrollment?.canComplete == true)
        early.changeEnrollment(OwnEnrollmentAction.COMPLETE, "")
        runCurrent()
        assertFalse(early.content().enrollment?.busy == true)

        fetch = { activity.copy(startsAt = now.minusSeconds(60), endsAt = now) }
        val finished = start(viewer(UserRole.HIGHSCHOOL_STUDENT))
        runCurrent()
        assertTrue(finished.content().enrollment?.canComplete == true)
        val pending = CompletableDeferred<Unit>()
        completeMutation = { note, revision ->
            pending.await()
            assertNull(note)
            assertEquals(original.updatedAt, revision)
            own = { original.copy(status = EnrollmentStatus.COMPLETED, updatedAt = now.plusSeconds(4)) }
        }
        finished.changeEnrollment(OwnEnrollmentAction.COMPLETE, "")
        runCurrent()
        assertTrue(finished.content().enrollment?.submitting == true)
        assertEquals(EnrollmentStatus.COMPLETED, finished.content().enrollment?.pendingStatus)
        pending.complete(Unit)
        runCurrent()
        assertEquals(8, finished.content().unreservedSeats)
        assertEquals(R.string.activity_enrollment_completed, finished.content().enrollment?.messageId)
        assertFalse(finished.content().enrollment?.canComplete == true)
        assertFalse(finished.content().enrollment?.canCancel == true)
    }

    @Test
    fun newerRevisionAndPermissionFailureRequireAReadBeforeAnotherCancellation() = runTest {
        for ((failure, message) in listOf(
            Reason.CONFLICT to R.string.activity_enrollment_conflict,
            Reason.ACCESS to R.string.activity_enrollment_access
        )) {
            val original = record()
            own = { original }
            val model = start()
            runCurrent()
            var calls = 0
            val newer = original.copy(updatedAt = now.plusSeconds(4))
            cancelMutation = { _, revision ->
                calls++
                assertEquals(original.updatedAt, revision)
                own = { newer }
                throw EnrollmentFailure(failure)
            }
            model.changeEnrollment(OwnEnrollmentAction.CANCEL, "Razlog")
            runCurrent()
            assertEquals(newer, model.content().enrollment?.record)
            assertEquals(message, model.content().enrollment?.errorId)
            model.changeEnrollment(OwnEnrollmentAction.CANCEL, "Ponovo")
            assertEquals(1, calls)
            model.checkEnrollment()
            runCurrent()
            assertTrue(model.content().enrollment?.canCancel == true)
        }
    }

    @Test
    fun cancellationTimeoutReadsCurrentStatusWithoutReplayingWrite() = runTest {
        val original = record()
        own = { original }
        val model = start()
        runCurrent()
        var calls = 0
        cancelMutation = { _, _ ->
            calls++
            awaitCancellation()
        }
        model.changeEnrollment(OwnEnrollmentAction.CANCEL, "Promena")
        advanceTimeBy(25_001)
        assertEquals(R.string.activity_enrollment_uncertain, model.content().enrollment?.errorId)
        model.changeEnrollment(OwnEnrollmentAction.CANCEL, "Promena")
        own = { original.copy(status = EnrollmentStatus.CANCELLED, updatedAt = now.plusSeconds(30)) }
        fetch = { activity.copy(reservedSeatCount = 3) }
        model.checkEnrollment()
        runCurrent()
        assertEquals(1, calls)
        assertEquals(9, model.content().unreservedSeats)
        assertEquals(R.string.activity_enrollment_cancelled, model.content().enrollment?.messageId)
    }

    @Test
    fun hiddenActivityShowsOnlyItsOwnersEnrollmentAndAllowsCancellation() = runTest {
        val original = record()
        own = { original }
        fetch = { activity.copy(status = ActivityStatus.REMOVED) }
        val model = start()
        runCurrent()
        val hidden = model.state.value as ActivityDetailState.RestrictedEnrollment
        assertTrue(hidden.enrollment.canCancel)
        assertFalse(hidden.enrollment.canComplete)
        assertTrue(schoolIds.isEmpty())
        cancelMutation = { _, revision ->
            assertEquals(original.updatedAt, revision)
            own = { original.copy(status = EnrollmentStatus.CANCELLED, updatedAt = now.plusSeconds(4)) }
        }
        model.changeEnrollment(OwnEnrollmentAction.CANCEL, "Promena")
        runCurrent()
        assertEquals(
            R.string.activity_enrollment_cancelled,
            (model.state.value as ActivityDetailState.RestrictedEnrollment).enrollment.messageId
        )
    }

    @Test
    fun ownedListLoadsPagesRefreshesTheSelectedRowAndHidesUnpublishedDetails() = runTest {
        val ownRecord = record()
        val older = ownRecord.copy(id = "second", activityId = "hidden", updatedAt = now.minusSeconds(5))
        val next = EnrollmentCursor(ownRecord.id, ownRecord.updatedAt)
        val requests = mutableListOf<EnrollmentCursor?>()
        listPage = {
            requests += it
            if (it == null) EnrollmentPage(listOf(ownRecord), next) else EnrollmentPage(listOf(older))
        }
        fetch = { if (it == activity.id) activity else activity.copy(id = it, status = ActivityStatus.CANCELLED) }
        val list = MyEnrollmentsViewModel(viewer(UserRole.STUDENT), enrollments, activities, schools)
        runCurrent()
        assertEquals("Akademija", list.state.value.rows.single().schoolName)
        list.loadMore()
        runCurrent()
        assertEquals(listOf(null, next), requests)
        assertEquals(listOf(ownRecord, older), list.state.value.rows.map { it.enrollment })
        assertNull(list.state.value.rows.last().activity)
        own = { older.copy(status = EnrollmentStatus.CANCELLED, updatedAt = now.plusSeconds(1)) }
        list.refreshRow(older.activityId)
        runCurrent()
        assertEquals(listOf("second", ownRecord.id), list.state.value.rows.map { it.enrollment.id })
        assertEquals(2, requests.size)
    }

    @Test
    fun ownedListFailsClosedOnForeignRecordsAndRecoversToEmptyOnRetry() = runTest {
        listPage = { EnrollmentPage(listOf(record().copy(studentId = "other"))) }
        val list = MyEnrollmentsViewModel(viewer(UserRole.HIGHSCHOOL_STUDENT), enrollments, activities, schools)
        runCurrent()
        assertEquals(R.string.activity_enrollment_invalid_data, list.state.value.errorId)
        assertTrue(list.state.value.rows.isEmpty())
        listPage = { EnrollmentPage(emptyList()) }
        list.refresh()
        runCurrent()
        assertFalse(list.state.value.loading)
        assertNull(list.state.value.errorId)
        assertTrue(list.state.value.rows.isEmpty())
    }

    private fun record() = Enrollment(
        "fixture-enrollment", activity.id, "viewer", EnrollmentStatus.ACTIVE, Instant.EPOCH,
        Instant.parse("2026-12-08T08:00:00.123456Z")
    )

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
        ActivityDetailViewModel(activity.id, viewer, activities, schools, enrollments, Clock.fixed(now, ZoneOffset.UTC)).also(viewModels::add)

    private val enrollments = object : EnrollmentRepository by FakeEnrollmentRepository("viewer") {
        override val isAvailable get() = enrollmentAvailable
        override suspend fun getOwnEnrollment(activityId: String): Enrollment? {
            readCount++
            return own(activityId)
        }
        override suspend fun listOwnEnrollmentPage(after: EnrollmentCursor?) = listPage(after)
        override suspend fun cancelOwnEnrollment(activityId: String, reason: String, revision: Instant) =
            cancelMutation(reason, revision)
        override suspend fun completeOwnEnrollment(activityId: String, note: String?, revision: Instant) =
            completeMutation(note, revision)
        override suspend fun applyToActivity(activityId: String): Enrollment {
            writeCount++
            return apply(activityId)
        }
    }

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
