package rs.astasad.app.features.activities

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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
import rs.astasad.app.data.demo.FakeActivityRepository
import rs.astasad.app.data.demo.FakeEnrollmentRepository
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.Enrollment
import rs.astasad.app.data.model.EnrollmentStatus
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.ActivityDetails
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.EnrollmentCursor
import rs.astasad.app.data.repository.EnrollmentFailure
import rs.astasad.app.data.repository.EnrollmentFailure.Reason
import rs.astasad.app.data.repository.EnrollmentRepository
import rs.astasad.app.data.repository.ParticipantIdentity
import rs.astasad.app.data.repository.RosterPage
import rs.astasad.app.data.repository.RosterParticipant

@OptIn(ExperimentalCoroutinesApi::class)
class ParticipantManagementViewModelTest {
    private val now = Instant.parse("2026-12-08T08:00:00Z")
    private var activity = PromoActivity(
        "activity", "school-one", "professor", "Radionica", "Opis",
        ActivityType.WORKSHOP, now.plusSeconds(100), now.plusSeconds(200), "Sala",
        2, 123, ActivityStatus.PUBLISHED, Instant.EPOCH, now, reservedSeatCount = 0
    )
    private val identity = ParticipantIdentity("student", "Demo student")
    private val row = RosterParticipant(
        Enrollment("enrollment", "activity", identity.studentId, EnrollmentStatus.ACTIVE, Instant.EPOCH, now.plusNanos(1000)),
        identity.displayName
    )
    private var roster = RosterPage(emptyList())
    private var listError: Reason? = null
    private val listCursors = mutableListOf<EnrollmentCursor?>()
    private val revisions = mutableListOf<Instant>()
    private var lookupCode: String? = null
    private var capacityWrite: Pair<ActivityDetails, Instant?>? = null
    private var addCount = 0
    private var checks = 0
    private var added: suspend () -> Enrollment = { row.enrollment }
    private var receiptConfirmed = false
    private var respondToRemoval: suspend () -> Unit = {}
    private val activities = object : ActivityRepository by FakeActivityRepository() {
        override suspend fun getActivity(activityId: String) = activity
        override suspend fun updateActivity(activityId: String, details: ActivityDetails, expectedUpdatedAt: Instant?) {
            capacityWrite = details to expectedUpdatedAt
            activity = activity.copy(capacity = details.capacity)
        }
    }
    private val enrollments = object : EnrollmentRepository by FakeEnrollmentRepository("manager") {
        override suspend fun listParticipantPage(activityId: String, after: EnrollmentCursor?): RosterPage {
            listCursors += after
            listError?.let { throw EnrollmentFailure(it) }
            return roster
        }

        override suspend fun inspectRosterInvitation(activityId: String, code: String): ParticipantIdentity {
            lookupCode = code
            return identity
        }

        override suspend fun redeemRosterInvitation(activityId: String, code: String) {
            addCount++
            added()
        }

        override suspend fun wasRosterInvitationRedeemed(activityId: String, code: String): Boolean {
            checks++
            return receiptConfirmed
        }

        override suspend fun getParticipant(activityId: String, studentId: String): RosterParticipant? {
            checks++
            return roster.items.firstOrNull { it.enrollment.studentId == studentId }
        }

        override suspend fun removeParticipant(activityId: String, studentId: String, revision: Instant) {
            revisions += revision
            roster = RosterPage(listOf(row.copy(enrollment = row.enrollment.copy(status = EnrollmentStatus.CANCELLED))))
            activity = activity.copy(reservedSeatCount = 0)
            respondToRemoval()
        }
    }

    @Before fun setup() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun activeProfessorOwnSchoolAndAdminCanLoadWhileOtherRolesFailClosed() = runTest {
        for (profile in listOf(
            user(UserRole.PROFESSOR, "other"),
            user(UserRole.STUDENT),
            user(UserRole.HIGHSCHOOL_STUDENT),
            user(UserRole.ADMIN).copy(status = AccountStatus.BANNED)
        )) {
            val model = model(profile)
            runCurrent()
            assertEquals(R.string.roster_access, model.state.value.errorId)
            assertNull(model.state.value.activity)
        }
        assertTrue(listCursors.isEmpty())
        for (profile in listOf(user(UserRole.ADMIN), user(UserRole.PROFESSOR, "school-one"))) {
            val model = model(profile)
            assertTrue(model.state.value.loading)
            runCurrent()
            assertTrue(model.state.value.canAdd)
            assertTrue(model.state.value.rows.isEmpty())
        }
        assertEquals(listOf(null, null), listCursors)
    }

    @Test
    fun lookupAndOneAddRefreshRosterAndSeatsAfterSuccess() = runTest {
        val model = model()
        runCurrent()
        model.changeCode("partial")
        model.lookup()
        assertEquals(R.string.roster_invalid_code, model.state.value.errorId)
        assertNull(lookupCode)
        model.changeCode(" 0123456789abcdef0123456789abcdef ")
        model.lookup()
        runCurrent()
        assertEquals("0123456789abcdef0123456789abcdef", lookupCode)
        assertEquals(identity, model.state.value.candidate)
        val pending = CompletableDeferred<Enrollment>()
        added = { pending.await() }
        model.add()
        model.add()
        runCurrent()
        assertEquals(1, addCount)
        assertTrue(model.state.value.busy)
        roster = RosterPage(listOf(row))
        activity = activity.copy(reservedSeatCount = 1)
        pending.complete(row.enrollment)
        runCurrent()
        assertEquals(listOf(row), model.state.value.rows)
        assertEquals(1, model.state.value.activity?.reservedSeatCount)
        assertEquals(R.string.roster_added, model.state.value.noticeId)
    }

    @Test
    fun removingSendsExactRevisionAndCannotRemoveFinishedOrAlreadyCancelledRows() = runTest {
        roster = RosterPage(listOf(row))
        activity = activity.copy(reservedSeatCount = 1)
        val model = model()
        runCurrent()
        model.remove(row.copy(enrollment = row.enrollment.copy(status = EnrollmentStatus.COMPLETED)))
        model.remove(row)
        model.remove(row)
        runCurrent()
        val history = model.state.value.rows.single()
        model.remove(history)
        runCurrent()
        assertEquals(listOf(row.enrollment.updatedAt), revisions)
        assertEquals(EnrollmentStatus.CANCELLED, history.enrollment.status)
        assertEquals(0, model.state.value.activity?.reservedSeatCount)
        assertEquals(R.string.roster_removed, model.state.value.noticeId)
    }

    @Test
    fun lostRemovalResponseRereadsTheRosterAndDoesNotRepeatTheWrite() = runTest {
        roster = RosterPage(listOf(row))
        activity = activity.copy(reservedSeatCount = 1)
        respondToRemoval = { throw EnrollmentFailure(Reason.OUTCOME_UNKNOWN) }
        val model = model()
        runCurrent()
        model.remove(row)
        runCurrent()

        assertEquals(listOf(row.enrollment.updatedAt), revisions)
        assertEquals(1, checks)
        assertEquals(EnrollmentStatus.CANCELLED, model.state.value.rows.single().enrollment.status)
        assertEquals(0, model.state.value.activity?.reservedSeatCount)
        assertEquals(R.string.roster_removed, model.state.value.noticeId)
        assertFalse(model.state.value.blocked)
    }

    @Test
    fun capacityCannotDropBelowReservationsAndValidEditPreservesAllOtherFields() = runTest {
        activity = activity.copy(reservedSeatCount = 2)
        val model = model()
        runCurrent()
        assertFalse(model.state.value.canAdd)
        model.updateCapacity("0")
        assertEquals(R.string.activity_create_capacity_invalid, model.state.value.errorId)
        model.updateCapacity("1")
        assertEquals(R.string.activity_edit_capacity_reserved, model.state.value.errorId)
        assertNull(capacityWrite)
        model.updateCapacity("3")
        runCurrent()
        assertEquals(now, capacityWrite?.second)
        assertEquals(ActivityDetails("Radionica", "Opis", ActivityType.WORKSHOP, now.plusSeconds(100),
            now.plusSeconds(200), "Sala", 3, 123), capacityWrite?.first)
        assertEquals(3, model.state.value.activity?.capacity)
        assertTrue(model.state.value.canAdd)
    }

    @Test
    fun lostInvitationResponseUsesReceiptWithoutRepeatingTheMutation() = runTest {
        val model = model()
        runCurrent()
        model.changeCode("0123456789abcdef0123456789abcdef")
        model.lookup()
        runCurrent()
        added = {
            receiptConfirmed = true
            roster = RosterPage(listOf(row))
            activity = activity.copy(reservedSeatCount = 1)
            throw EnrollmentFailure(Reason.OUTCOME_UNKNOWN)
        }
        model.add()
        model.add()
        runCurrent()
        assertEquals(1, addCount)
        assertEquals(1, checks)
        assertEquals(R.string.roster_added, model.state.value.noticeId)
        assertEquals(1, model.state.value.activity?.reservedSeatCount)
        assertEquals(listOf(row), model.state.value.rows)
    }

    @Test
    fun uncertainWriteChecksServerAndPermissionsFailureClearsPreviousRoster() = runTest {
        val model = model()
        runCurrent()
        model.changeCode("0123456789abcdef0123456789abcdef")
        model.lookup()
        runCurrent()
        added = { throw EnrollmentFailure(Reason.OUTCOME_UNKNOWN) }
        model.add()
        runCurrent()
        assertEquals(1, checks)
        assertEquals(1, addCount)
        assertTrue(model.state.value.blocked)
        assertEquals(R.string.roster_uncertain, model.state.value.errorId)
        model.add()
        runCurrent()
        assertEquals(1, addCount)
        roster = RosterPage(listOf(row))
        model.refresh()
        runCurrent()
        assertFalse(model.state.value.blocked)
        assertEquals(listOf(row), model.state.value.rows)
        listError = Reason.ACCESS
        model.refresh()
        runCurrent()
        assertEquals(R.string.roster_access, model.state.value.errorId)
        assertTrue(model.state.value.rows.isEmpty())
        assertNull(model.state.value.activity)
    }

    private fun user(role: UserRole, schoolId: String? = null) =
        UserProfile("manager", "Osoba", "manager@example.invalid", role, AccountStatus.ACTIVE, Instant.EPOCH, schoolId)

    private fun model(viewer: UserProfile = user(UserRole.ADMIN)) =
        ParticipantManagementViewModel(activity.id, viewer, activities, enrollments, Clock.fixed(now, ZoneOffset.UTC))
}
