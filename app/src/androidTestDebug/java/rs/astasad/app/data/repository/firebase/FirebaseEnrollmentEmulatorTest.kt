package rs.astasad.app.data.repository.firebase

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rs.astasad.app.BuildConfig
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.EnrollmentStatus
import rs.astasad.app.data.repository.ActivityDetails
import rs.astasad.app.data.repository.EnrollmentFailure
import rs.astasad.app.data.repository.EnrollmentFailure.Reason

@RunWith(AndroidJUnit4::class)
class FirebaseEnrollmentEmulatorTest {
    @Test
    fun seededRolesCanEnrollReadTheirOwnRevisionAndSendThatRevisionToTrustedWrites() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("fb14EnrollmentEmulator") == "true")
        val password = checkNotNull(arguments.getString("fb14SeedPassword"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertFalse(BuildConfig.FIREBASE_DEV_CLOUD)
        assertEquals("a-sta-sad-dev", FirebaseApp.getInstance().options.projectId)
        val auth = FirebaseAuthRepository(context)
        val activities = FirebaseActivityRepository(context)

        try {
            withTimeout(90_000) {
                val admin = "fb05-admin-01"
                auth.signIn("$admin@example.invalid", password)
                val start = Instant.now().plusSeconds(3600)
                val activity = activities.createActivity(
                    ActivityDetails(
                        "FB-14 radionica", "Test prijave", ActivityType.WORKSHOP,
                        start, start.plusSeconds(3600), "Sala", 2, 0
                    ),
                    "fb05-school-01"
                )
                val id = activity.id

                expect(Reason.ACCESS) { FirebaseEnrollmentRepository(context, admin).applyToActivity(id) }
                val student = "fb05-student-01"
                auth.signIn("$student@example.invalid", password)
                val university = FirebaseEnrollmentRepository(context, student)
                assertNull(university.getOwnEnrollment(id))
                val enrolled = university.applyToActivity(id)
                assertEquals(enrolled, university.getOwnEnrollment(id))
                assertEquals(1, activities.getActivity(id)?.reservedSeatCount)
                assertTrue(university.listOwnEnrollments().any { it.id == enrolled.id && it.studentId == student })
                expect(Reason.ALREADY_ENROLLED) { university.applyToActivity(id) }
                expect(Reason.NOT_ENDED) { university.completeOwnEnrollment(id, "Utisci", enrolled.updatedAt) }

                val highschool = "fb05-highschool-01"
                auth.signIn("$highschool@example.invalid", password)
                expect(Reason.ACCESS) { university.getOwnEnrollment(id) }
                val prospective = FirebaseEnrollmentRepository(context, highschool)
                assertNull(prospective.getOwnEnrollment(id))
                val second = prospective.applyToActivity(id)
                assertEquals(highschool, second.studentId)
                assertEquals(2, activities.getActivity(id)?.reservedSeatCount)
                prospective.cancelOwnEnrollment(id, "Promena rasporeda", second.updatedAt)
                assertEquals(EnrollmentStatus.CANCELLED, prospective.getOwnEnrollment(id)?.status)
                assertEquals(1, activities.getActivity(id)?.reservedSeatCount)
            }
        } finally {
            auth.signOut()
        }
    }

    private suspend fun expect(reason: Reason, operation: suspend () -> Unit) {
        try {
            operation()
            throw AssertionError("Expected enrollment failure: $reason")
        } catch (failure: EnrollmentFailure) {
            assertEquals(reason, failure.reason)
        }
    }
}
