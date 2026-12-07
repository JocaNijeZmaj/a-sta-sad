package rs.astasad.app.data.repository.firebase

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rs.astasad.app.BuildConfig
import rs.astasad.app.FirebaseDevApplication
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityTimeSlot
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.repository.ActivityDetails
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.ActivityFilter

@RunWith(AndroidJUnit4::class)
class FirebaseActivityEmulatorTest {
    @Test
    fun seededRolesCanReadAndManageActivitiesWithinTheirScope() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("fb12ActivityEmulator") == "true")
        val password = checkNotNull(arguments.getString("fb12SeedPassword")) { "Supply the local FB-05 seed password" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(BuildConfig.FIREBASE_FUNCTIONS_EMULATOR_ORIGIN.isNotEmpty())
        assertTrue(context.applicationContext is FirebaseDevApplication)
        assertEquals("a-sta-sad-dev", FirebaseApp.getInstance().options.projectId)

        val auth = FirebaseAuthRepository(context)
        val repository = FirebaseActivityRepository(context)
        val start = Instant.parse("2026-12-12T09:00:00Z")
        val details = ActivityDetails(
            "FB-11 verification", "Disposable fixture", ActivityType.WORKSHOP,
            start, start.plusSeconds(3_600), "Emulator classroom", 12, 0
        )
        val schoolId = "fb05-school-01"
        val otherSchoolId = "fb05-school-02"
        val otherActivityId = "fb05-activity-02"
        try {
            withTimeout(90_000) {
                auth.signIn("fb05-admin-01@example.invalid", password)
                val reference = Instant.parse("2026-12-08T00:00:00Z")
                assertEquals(3, repository.listActivities(ActivityFilter(startsBefore = reference)).size)
                assertEquals(7, repository.listActivities(ActivityFilter(startsFrom = reference)).size)
                assertNull(repository.getActivity("fb12-missing"))
                val adminActivity = repository.createActivity(details, otherSchoolId)
                repository.updateActivity(adminActivity.id, details.copy(title = "FB-12 admin edit"), adminActivity.updatedAt)
                val edited = checkNotNull(repository.getActivity(adminActivity.id))
                expectFailure(ActivityFailure.Reason.STALE_ACTIVITY) {
                    repository.updateActivity(edited.id, details, adminActivity.updatedAt)
                }
                expectFailure(ActivityFailure.Reason.STALE_ACTIVITY) {
                    repository.cancelActivity(edited.id, adminActivity.updatedAt)
                }
                repository.cancelActivity(edited.id, edited.updatedAt)
                val cancelled = checkNotNull(repository.getActivity(edited.id))
                assertEquals(ActivityStatus.CANCELLED, cancelled.status)
                assertEquals(adminActivity.createdAt, cancelled.createdAt)
                assertEquals(adminActivity.authorId, cancelled.authorId)
                assertEquals(adminActivity.schoolId, cancelled.schoolId)
                assertEquals(adminActivity.reservedSeatCount, cancelled.reservedSeatCount)
                assertTrue(repository.listActivities().none { it.id == cancelled.id })

                auth.signIn("fb05-professor-01@example.invalid", password)
                assertEquals(otherSchoolId, repository.getActivity(otherActivityId)?.schoolId)
                expectDenial { repository.getActivity(adminActivity.id) }
                expectDenial { repository.listActivities(ActivityFilter(status = ActivityStatus.CANCELLED)) }
                expectDenial { repository.updateActivity(otherActivityId, details) }
                val own = repository.createActivity(details)
                assertEquals(schoolId, own.schoolId)
                assertEquals("fb05-professor-01", own.authorId)
                repository.updateActivity(own.id, details.copy(capacity = 13))
                repository.cancelActivity(own.id)
                val scoped = ActivityFilter(schoolId = schoolId, status = ActivityStatus.CANCELLED)
                assertTrue(repository.listActivities(scoped).any { it.id == own.id && it.capacity == 13 })
                repository.removeActivity(own.id)
                assertEquals(ActivityStatus.REMOVED, repository.getActivity(own.id)?.status)

                for (email in listOf("fb05-student-01@example.invalid", "fb05-highschool-01@example.invalid")) {
                    auth.signIn(email, password)
                    assertEquals(10, repository.listActivities().size)
                    assertEquals(otherActivityId, repository.getActivity(otherActivityId)?.id)
                    expectDenial { repository.getActivity(adminActivity.id) }
                    expectDenial { repository.getActivity(own.id) }
                    expectDenial { repository.listActivities(scoped) }
                    expectDenial { repository.createActivity(details, schoolId) }
                    expectDenial { repository.updateActivity(otherActivityId, details) }
                    expectDenial { repository.removeActivity(otherActivityId) }
                }

                auth.signIn("fb05-admin-01@example.invalid", password)
                repository.removeActivity(adminActivity.id)
                assertEquals(ActivityStatus.REMOVED, repository.getActivity(adminActivity.id)?.status)
            }
        } finally {
            auth.signOut()
        }
    }

    @Test
    fun schedulesUseDirectFirestoreForAllRolesAndKeepTheExactRevision() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("fb12ActivityEmulator") == "true")
        val password = checkNotNull(arguments.getString("fb12SeedPassword"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val auth = FirebaseAuthRepository(context)
        val repository = FirebaseActivityRepository(context)
        val start = Instant.parse("2026-12-14T09:00:00Z")
        val details = ActivityDetails(
            "SPARK-09", "Disposable emulator schedule", ActivityType.WORKSHOP,
            start, start.plusSeconds(3600), "Emulator classroom", 12, 0
        )
        var cleanupId: String? = null
        try {
            withTimeout(90_000) {
                auth.signIn("fb05-admin-01@example.invalid", password)
                val created = repository.createActivity(details, "fb05-school-01")
                cleanupId = created.id
                val terms = (0 until 24).map { index ->
                    val begins = start.plusSeconds(index * 3600L)
                    ActivityTimeSlot(if (index == 0) "legacy" else "slot-$index", begins, begins.plusSeconds(3600))
                }
                repository.updateActivitySchedule(created.id, terms.reversed(), created.updatedAt)
                val scheduled = checkNotNull(repository.getActivity(created.id))
                assertEquals(terms, scheduled.timeSlots)
                assertEquals(terms.last().endsAt, scheduled.endsAt)
                expectFailure(ActivityFailure.Reason.STALE_ACTIVITY) {
                    repository.updateActivitySchedule(created.id, terms.take(1), created.updatedAt)
                }
                auth.signIn("fb05-professor-02@example.invalid", password)
                expectDenial { repository.updateActivitySchedule(created.id, terms.take(1), scheduled.updatedAt) }
                auth.signIn("fb05-professor-01@example.invalid", password)
                val edited = terms[0].copy(endsAt = start.plusSeconds(1800))
                repository.updateActivitySchedule(created.id, listOf(edited), scheduled.updatedAt)
                val refreshed = checkNotNull(repository.getActivity(created.id))
                assertEquals(listOf(edited), refreshed.timeSlots)
                assertEquals(created.reservedSeatCount, refreshed.reservedSeatCount)
                repository.cancelActivity(created.id, refreshed.updatedAt)
                val cancelled = checkNotNull(repository.getActivity(created.id))
                repository.updateActivitySchedule(created.id, listOf(edited, terms[1]), cancelled.updatedAt)
                val final = checkNotNull(repository.getActivity(created.id))
                assertEquals(ActivityStatus.CANCELLED, final.status)
                for (role in listOf("student", "highschool")) {
                    auth.signIn("fb05-$role-01@example.invalid", password)
                    expectDenial { repository.updateActivitySchedule(created.id, terms.take(1), final.updatedAt) }
                }
            }
        } finally {
            try {
                if (cleanupId != null) {
                    auth.signIn("fb05-admin-01@example.invalid", password)
                    repository.removeActivity(checkNotNull(cleanupId))
                }
            } finally {
                auth.signOut()
            }
        }
    }

    private suspend fun expectDenial(operation: suspend () -> Unit) {
        expectFailure(ActivityFailure.Reason.PERMISSION_DENIED, operation)
    }

    private suspend fun expectFailure(reason: ActivityFailure.Reason, operation: suspend () -> Unit) {
        try {
            operation()
            throw AssertionError("Expected activity operation to fail with $reason")
        } catch (failure: ActivityFailure) {
            assertEquals(reason, failure.reason)
        }
    }
}
