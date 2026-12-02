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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import rs.astasad.app.R
import rs.astasad.app.data.demo.DemoData
import rs.astasad.app.data.demo.FakeActivityRepository
import rs.astasad.app.data.demo.FakeSchoolRepository
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityTimeSlot
import rs.astasad.app.data.model.scheduledTerms
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.ActivityCursor
import rs.astasad.app.data.repository.ActivityDetails
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.ActivityFailure.Reason
import rs.astasad.app.data.repository.ActivityFilter
import rs.astasad.app.data.repository.ActivityOrder
import rs.astasad.app.data.repository.ActivityPage
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.firebase.requireActivityMutation

@OptIn(ExperimentalCoroutinesApi::class)
class ActivityManagementTest {
    private val now = Instant.parse("2026-12-08T08:00:00Z")
    private val original = DemoData.publishedActivities.first().copy(
        startsAt = now.minusSeconds(59), endsAt = now.plusSeconds(31), capacity = 10, reservedSeatCount = 3,
        costMinorUnits = 12345, updatedAt = now.minusSeconds(100)
    )
    private var current: PromoActivity? = original
    private var update: suspend () -> Unit = {}
    private val scheduleWrites = mutableListOf<Pair<List<ActivityTimeSlot>, Instant>>()
    private val writes = mutableListOf<Pair<ActivityDetails, Instant?>>()
    private val transitions = mutableListOf<Pair<ActivityStatus, Instant?>>()
    private val queries = mutableListOf<Pair<ActivityFilter, ActivityCursor?>>()
    private var page: (ActivityCursor?) -> ActivityPage = { ActivityPage(emptyList()) }
    private val schools = FakeSchoolRepository()
    private val activities = object : ActivityRepository by FakeActivityRepository() {
        override suspend fun getActivity(activityId: String) = current
        override suspend fun updateActivity(activityId: String, details: ActivityDetails, expectedUpdatedAt: Instant?) {
            writes += details to expectedUpdatedAt
            update()
        }
        override suspend fun updateActivitySchedule(
            activityId: String, slots: List<ActivityTimeSlot>, expectedUpdatedAt: Instant
        ) {
            scheduleWrites += slots to expectedUpdatedAt
            update()
            current = current?.copy(
                timeSlots = slots, startsAt = slots.first().startsAt, endsAt = slots.last().endsAt, updatedAt = now
            )
        }
        override suspend fun cancelActivity(activityId: String, expectedUpdatedAt: Instant?) {
            transitions += ActivityStatus.CANCELLED to expectedUpdatedAt
            update()
        }
        override suspend fun removeActivity(activityId: String, expectedUpdatedAt: Instant?) {
            transitions += ActivityStatus.REMOVED to expectedUpdatedAt
            update()
        }
        override suspend fun listActivityPage(filter: ActivityFilter, order: ActivityOrder, after: ActivityCursor?): ActivityPage {
            queries += filter to after
            assertEquals(ActivityOrder.DESCENDING, order)
            return page(after)
        }
    }

    @Before fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test
    fun adminAndOwnSchoolProfessorEditWithOriginalRevisionAndExactUnchangedTimes() = runTest {
        for (role in listOf(UserRole.ADMIN, UserRole.PROFESSOR)) {
            val model = edit(profile(role, original.schoolId.takeIf { role == UserRole.PROFESSOR }))
            runCurrent()
            assertEquals(original, model.state.value.activity)
            assertEquals("123,45", model.state.value.form.cost)
            assertFalse(model.state.value.hasChanges)
            model.updateForm(ActivityCreateField.TITLE) { it.copy(title = "Novi naslov") }
            model.save()
            runCurrent()
            assertEquals(ActivityEditResult.SAVED, model.state.value.result)
            val (details, revision) = writes.last()
            assertEquals(original.updatedAt, revision)
            assertEquals("Novi naslov", details.title)
            assertEquals(original.startsAt, details.startsAt)
            assertEquals(original.endsAt, details.endsAt)
        }
    }

    @Test
    fun blockedRolesAndRemovedActivitiesCannotMutate() = runTest {
        val viewers = listOf(
            profile(UserRole.STUDENT), profile(UserRole.HIGHSCHOOL_STUDENT),
            profile(UserRole.PROFESSOR, "other"), profile(UserRole.ADMIN).copy(status = AccountStatus.BANNED)
        )
        for (viewer in viewers) {
            val model = edit(viewer)
            runCurrent()
            assertEquals(R.string.activity_edit_access, model.state.value.error)
            model.cancelActivity()
            model.removeActivity()
            model.save()
        }
        current = original.copy(status = ActivityStatus.REMOVED)
        val removed = edit()
        runCurrent()
        assertEquals(R.string.activity_edit_status_error, removed.state.value.error)
        assertTrue(writes.isEmpty() && transitions.isEmpty())
    }

    @Test
    fun rejectsInvalidDatesNegativePriceAndCapacityBelowReservations() = runTest {
        val model = edit()
        runCurrent()
        model.updateForm(ActivityCreateField.START) { it.copy(startsAt = "31.02.2026. 12:00", capacity = "0", cost = "-10") }
        model.save()
        assertEquals(setOf(ActivityCreateField.START, ActivityCreateField.CAPACITY, ActivityCreateField.COST),
            model.state.value.errors.keys)
        model.updateForm(ActivityCreateField.CAPACITY) { original.toActivityForm().copy(capacity = "2") }
        model.save()
        assertEquals(R.string.activity_edit_capacity_reserved, model.state.value.errors[ActivityCreateField.CAPACITY])
        assertTrue(writes.isEmpty())
    }

    @Test
    fun rejectsRepeatedWritesAndRequestsReloadOnStaleRevision() = runTest {
        val pending = CompletableDeferred<Unit>()
        update = { pending.await() }
        val model = edit()
        runCurrent()
        model.updateForm(ActivityCreateField.TITLE) { it.copy(title = "Lokalno") }
        model.save()
        model.save()
        model.cancelActivity()
        runCurrent()
        assertTrue(model.state.value.submitting)
        assertEquals(1, writes.size)
        assertTrue(transitions.isEmpty())

        pending.completeExceptionally(ActivityFailure(Reason.STALE_ACTIVITY))
        runCurrent()
        assertTrue(model.state.value.needsReload)
        assertEquals(R.string.activity_edit_stale, model.state.value.error)
        model.removeActivity()
        assertTrue(transitions.isEmpty())
        current = original.copy(title = "Promena na serveru", updatedAt = now)
        model.reload()
        runCurrent()
        assertEquals("Promena na serveru", model.state.value.form.title)
        assertFalse(model.state.value.needsReload)
    }

    @Test
    fun editsAndRemovesTermsByStableIdWithoutRemovingTheOnlyTerm() = runTest {
        val model = edit()
        runCurrent()
        val first = original.scheduledTerms().single()
        model.removeTerm(first)
        assertTrue(scheduleWrites.isEmpty())

        model.openTerm(null)
        model.changeTerm("08.12.2026. 10:00", "08.12.2026. 11:00")
        model.saveTerm()
        model.saveTerm()
        runCurrent()
        val (added, revision) = scheduleWrites.single()
        assertEquals(original.updatedAt, revision)
        assertEquals(first, added.first())
        val second = added.last()
        assertTrue(model.state.value.scheduleSaved)

        model.openTerm(second)
        model.changeTerm("08.12.2026. 10:30", "08.12.2026. 11:30")
        model.saveTerm()
        runCurrent()
        val edited = scheduleWrites.last().first.last()
        assertEquals(second.id, edited.id)
        assertEquals(now, scheduleWrites.last().second)
        model.removeTerm(edited)
        runCurrent()
        assertEquals(listOf(first), current?.timeSlots)
        assertEquals(original.reservedSeatCount, current?.reservedSeatCount)
    }

    @Test
    fun blocksOverlapAndRequiresReloadBeforeRetryingAnUncertainScheduleWrite() = runTest {
        val model = edit()
        runCurrent()
        model.openTerm(null)
        model.changeTerm("08.12.2026. 09:00", "08.12.2026. 09:30")
        model.saveTerm()
        assertEquals(R.string.activity_slots_overlap, model.state.value.scheduleDraft?.endError)
        assertTrue(scheduleWrites.isEmpty())

        update = { throw ActivityFailure(Reason.UNAVAILABLE) }
        model.changeTerm("08.12.2026. 10:00", "08.12.2026. 11:00")
        model.saveTerm()
        runCurrent()
        assertTrue(model.state.value.needsReload)
        model.openTerm(null)
        assertNull(model.state.value.scheduleDraft)
        assertEquals(1, scheduleWrites.size)
    }

    @Test
    fun cancellationAndSoftRemovalUseCurrentRevisionAndShowPermissionErrors() = runTest {
        val published = edit()
        runCurrent()
        published.cancelActivity()
        runCurrent()
        assertEquals(ActivityEditResult.CANCELLED, published.state.value.result)
        assertEquals(ActivityStatus.CANCELLED to original.updatedAt, transitions.single())

        current = original.copy(status = ActivityStatus.CANCELLED, updatedAt = now)
        val cancelled = edit()
        runCurrent()
        cancelled.cancelActivity()
        runCurrent()
        assertEquals(1, transitions.size)
        update = { throw ActivityFailure(Reason.PERMISSION_DENIED) }
        cancelled.removeActivity()
        runCurrent()
        assertEquals(ActivityStatus.REMOVED to now, transitions.last())
        assertEquals(R.string.activity_edit_access, cancelled.state.value.error)
        assertNull(cancelled.state.value.result)
        assertFalse(cancelled.state.value.busy)

        update = {}
        cancelled.removeActivity()
        runCurrent()
        assertEquals(ActivityEditResult.REMOVED, cancelled.state.value.result)
    }

    @Test
    fun repositoryMutationGuardChecksScopeBeforeRevision() {
        original.requireActivityMutation(profile(UserRole.ADMIN), original.updatedAt)
        original.requireActivityMutation(profile(UserRole.PROFESSOR, original.schoolId), original.updatedAt)
        for ((viewer, reason) in listOf(
            profile(UserRole.PROFESSOR, "other") to Reason.PERMISSION_DENIED,
            profile(UserRole.STUDENT) to Reason.PERMISSION_DENIED,
            profile(UserRole.HIGHSCHOOL_STUDENT) to Reason.PERMISSION_DENIED,
            profile(UserRole.ADMIN) to Reason.STALE_ACTIVITY
        )) {
            val failure = assertThrows(ActivityFailure::class.java) {
                original.requireActivityMutation(viewer, now)
            }
            assertEquals(reason, failure.reason)
        }
    }

    @Test
    fun managementScopesUnpublishedQueriesPaginatesAndClassifiesByEndTime() = runTest {
        val ongoing = original.copy(status = ActivityStatus.CANCELLED)
        val finished = ongoing.copy(id = "finished", endsAt = now)
        val anotherSchool = ongoing.copy(id = "another", schoolId = "other")
        val next = ActivityCursor(ongoing.startsAt, ongoing.id)
        page = { after ->
            if (after == null) ActivityPage(listOf(ongoing, anotherSchool), next)
            else ActivityPage(listOf(finished))
        }
        val professor = list(profile(UserRole.PROFESSOR, original.schoolId))
        runCurrent()
        assertEquals(ActivityFilter(schoolId = original.schoolId, status = ActivityStatus.CANCELLED) to null, queries.last())
        professor.selectDate(ActivityDateFilter.UPCOMING)
        assertEquals(listOf(ongoing), professor.state.value.items.map { it.activity })
        professor.selectDate(ActivityDateFilter.PAST)
        assertTrue(professor.state.value.items.isEmpty())
        assertTrue(professor.state.value.hasMore)
        professor.loadMore()
        runCurrent()
        assertEquals(next, queries.last().second)
        assertEquals(listOf(finished), professor.state.value.items.map { it.activity })

        val admin = list(profile(UserRole.ADMIN))
        runCurrent()
        assertNull(queries.last().first.schoolId)
        assertEquals(listOf(ongoing, anotherSchool), admin.state.value.items.map { it.activity })
        page = { ActivityPage(listOf(ongoing.copy(status = ActivityStatus.REMOVED))) }
        admin.selectStatus(ActivityStatus.REMOVED)
        runCurrent()
        assertEquals(ActivityStatus.REMOVED, queries.last().first.status)
        assertEquals(ActivityStatus.REMOVED, admin.state.value.items.single().activity.status)
        val denied = list(profile(UserRole.HIGHSCHOOL_STUDENT))
        runCurrent()
        assertEquals(R.string.activities_error_access, denied.state.value.error)
        assertEquals(4, queries.size)
    }

    private fun profile(role: UserRole, school: String? = null) =
        UserProfile("viewer", "Demo", "test@example.invalid", role, AccountStatus.ACTIVE, Instant.EPOCH, school)

    private fun edit(viewer: UserProfile = profile(UserRole.ADMIN)) =
        ActivityEditViewModel(original.id, viewer, activities, schools)

    private fun list(viewer: UserProfile) = ActivityManagementViewModel(
        viewer, ActivityStatus.CANCELLED, activities, schools, Clock.fixed(now, ZoneOffset.UTC)
    )
}
