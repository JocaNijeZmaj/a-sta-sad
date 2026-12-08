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
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.EnrollmentStatus
import rs.astasad.app.data.repository.ActivityDetails
import rs.astasad.app.data.repository.EnrollmentFailure
import rs.astasad.app.data.repository.EnrollmentFailure.Reason

@RunWith(AndroidJUnit4::class)
class FirebaseEnrollmentEmulatorTest {
    @Test
    fun seededRolesCanEnrollCancelAndRejoinWithExactRevisions() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("fb14EnrollmentEmulator") == "true")
        val password = checkNotNull(arguments.getString("fb14SeedPassword"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(!BuildConfig.FIREBASE_CLOUD)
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
                val cancelled = checkNotNull(prospective.getOwnEnrollment(id))
                assertEquals(EnrollmentStatus.CANCELLED, cancelled.status)
                assertEquals("Promena rasporeda", cancelled.cancellationReason)
                assertTrue(cancelled.updatedAt >= second.updatedAt)
                assertEquals(1, activities.getActivity(id)?.reservedSeatCount)

                val rejoined = prospective.applyToActivity(id)
                assertEquals(second.id, rejoined.id)
                assertEquals(second.createdAt, rejoined.createdAt)
                assertEquals(EnrollmentStatus.ACTIVE, rejoined.status)
                assertNull(rejoined.cancellationReason)
                assertTrue(rejoined.updatedAt > cancelled.updatedAt)
                assertEquals(2, activities.getActivity(id)?.reservedSeatCount)
                expect(Reason.CONFLICT) { prospective.cancelOwnEnrollment(id, "Zastarela prijava", second.updatedAt) }
                expect(Reason.INVALID_INPUT) { prospective.cancelOwnEnrollment(id, " ", rejoined.updatedAt) }

                auth.signIn("$admin@example.invalid", password)
                activities.removeActivity(id, checkNotNull(activities.getActivity(id)).updatedAt)
                auth.signIn("$highschool@example.invalid", password)
                prospective.cancelOwnEnrollment(id, "Otkazana aktivnost", rejoined.updatedAt)
                prospective.cancelOwnEnrollment(id, "Ponovljen zahtev", rejoined.updatedAt)
                assertEquals("Otkazana aktivnost", prospective.getOwnEnrollment(id)?.cancellationReason)
                auth.signIn("$admin@example.invalid", password)
                assertEquals(1, activities.getActivity(id)?.reservedSeatCount)
            }
        } finally {
            auth.signOut()
        }
    }

    @Test
    fun rosterReadsAreSchoolScopedAndUseEnrollmentNameSnapshots() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("fb14EnrollmentEmulator") == "true")
        val password = checkNotNull(arguments.getString("fb14SeedPassword"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("a-sta-sad-dev", FirebaseApp.getInstance().options.projectId)
        val auth = FirebaseAuthRepository(context)
        val activities = FirebaseActivityRepository(context)

        try {
            withTimeout(90_000) {
                val admin = "fb05-admin-01"
                val professor = "fb05-professor-01"
                val student = "fb05-student-01"
                val highschool = "fb05-highschool-01"
                val start = Instant.now().plusSeconds(3600)
                val details = ActivityDetails(
                    "Radionica za spisak", "Provera spiska učesnika", ActivityType.WORKSHOP,
                    start, start.plusSeconds(3600), "Sala", 2, 0
                )
                auth.signIn("$admin@example.invalid", password)
                val own = activities.createActivity(details, "fb05-school-01").id
                val other = activities.createActivity(details, "fb05-school-02").id

                auth.signIn("$student@example.invalid", password)
                val studentRepository = FirebaseEnrollmentRepository(context, student)
                val enrollment = studentRepository.applyToActivity(own)
                val otherEnrollment = studentRepository.applyToActivity(other)
                expect(Reason.ACCESS) { studentRepository.listParticipantPage(own) }

                auth.signIn("$professor@example.invalid", password)
                val roster = FirebaseEnrollmentRepository(context, professor)
                val row = roster.listParticipantPage(own).items.single()
                assertEquals(enrollment, row.enrollment)
                assertEquals("Demo student 1", row.displayName)
                assertEquals(row, roster.getParticipant(own, student))
                assertNull(roster.getParticipant(own, highschool))
                expect(Reason.ACCESS) { roster.listParticipantPage(other) }
                expect(Reason.ACCESS) { roster.getParticipant(other, student) }
                expect(Reason.ACCESS) { roster.removeParticipant(other, student, otherEnrollment.updatedAt) }

                auth.signIn("$highschool@example.invalid", password)
                val firstCode = FirebaseEnrollmentRepository(context, highschool).createRosterInvitation(own)
                auth.signIn("$professor@example.invalid", password)
                val candidate = roster.inspectRosterInvitation(own, firstCode.code)
                assertEquals(highschool, candidate.studentId)
                roster.redeemRosterInvitation(own, firstCode.code)
                val added = checkNotNull(roster.getParticipant(own, highschool)).enrollment
                assertEquals(candidate.displayName, roster.getParticipant(own, highschool)?.displayName)
                expect(Reason.CONFLICT) { roster.removeParticipant(own, highschool, added.updatedAt.minusNanos(1000)) }
                roster.removeParticipant(own, highschool, added.updatedAt)
                val removed = checkNotNull(roster.getParticipant(own, highschool)).enrollment
                assertEquals(EnrollmentStatus.CANCELLED, removed.status)
                assertEquals("Prijavu je otkazao organizator aktivnosti.", removed.cancellationReason)
                expect(Reason.CLOSED) { roster.removeParticipant(own, highschool, removed.updatedAt) }
                assertEquals(candidate.displayName, roster.getParticipant(own, highschool)?.displayName)
                assertEquals(1, activities.getActivity(own)?.reservedSeatCount)

                auth.signIn("$highschool@example.invalid", password)
                val invitation = try {
                    FirebaseEnrollmentRepository(context, highschool).createRosterInvitation(own)
                } catch (error: EnrollmentFailure) {
                    throw AssertionError("Could not issue the re-enrollment invitation", error)
                }
                assertEquals(32, invitation.code.length)
                auth.signIn("$professor@example.invalid", password)
                assertEquals(highschool, roster.inspectRosterInvitation(own, invitation.code).studentId)
                roster.redeemRosterInvitation(own, invitation.code)
                assertTrue(roster.wasRosterInvitationRedeemed(own, invitation.code))
                assertEquals(EnrollmentStatus.ACTIVE, roster.getParticipant(own, highschool)?.enrollment?.status)
                assertEquals(added.createdAt, roster.getParticipant(own, highschool)?.enrollment?.createdAt)
                expect(Reason.INELIGIBLE_PARTICIPANT) { roster.redeemRosterInvitation(own, invitation.code) }
                assertEquals(2, activities.getActivity(own)?.reservedSeatCount)

                auth.signIn("$admin@example.invalid", password)
                val adminRoster = FirebaseEnrollmentRepository(context, admin)
                assertEquals(2, adminRoster.listParticipantPage(own).items.size)
                assertEquals(student, adminRoster.listParticipantPage(other).items.single().enrollment.studentId)
                adminRoster.removeParticipant(other, student, otherEnrollment.updatedAt)
                assertEquals(0, activities.getActivity(other)?.reservedSeatCount)
                auth.signIn("$highschool@example.invalid", password)
                val crossSchoolCode = FirebaseEnrollmentRepository(context, highschool).createRosterInvitation(other)
                auth.signIn("$admin@example.invalid", password)
                adminRoster.redeemRosterInvitation(other, crossSchoolCode.code)
                assertEquals(EnrollmentStatus.ACTIVE, adminRoster.getParticipant(other, highschool)?.enrollment?.status)
                assertEquals(1, activities.getActivity(other)?.reservedSeatCount)
            }
        } finally {
            auth.signOut()
        }
    }

    @Test
    fun completingAnEndedActivityKeepsBothReservedSeats() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("fb14EnrollmentEmulator") == "true")
        val password = checkNotNull(arguments.getString("fb14SeedPassword"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("a-sta-sad-dev", FirebaseApp.getInstance().options.projectId)
        val auth = FirebaseAuthRepository(context)
        val activities = FirebaseActivityRepository(context)

        try {
            withTimeout(90_000) {
                val starts = Instant.now().plusSeconds(3600)
                val details = ActivityDetails(
                    "Radionica za završetak", "Provera završetka", ActivityType.WORKSHOP,
                    starts, starts.plusSeconds(3600), "Sala", 2, 0
                )
                val admin = "fb05-admin-01@example.invalid"
                auth.signIn(admin, password)
                val id = activities.createActivity(details, "fb05-school-01").id
                val owners = listOf("fb05-student-01", "fb05-highschool-01")
                val enrollments = owners.associateWith { uid ->
                    auth.signIn("$uid@example.invalid", password)
                    FirebaseEnrollmentRepository(context, uid).applyToActivity(id)
                }

                auth.signIn(admin, password)
                val current = checkNotNull(activities.getActivity(id))
                val now = Instant.now()
                activities.updateActivity(
                    id, details.copy(startsAt = now.minusSeconds(7200), endsAt = now.minusSeconds(3600)), current.updatedAt
                )
                val ended = checkNotNull(activities.getActivity(id))
                for ((index, uid) in owners.withIndex()) {
                    auth.signIn("$uid@example.invalid", password)
                    val repository = FirebaseEnrollmentRepository(context, uid)
                    val enrollment = checkNotNull(enrollments[uid])
                    expect(Reason.CONFLICT) {
                        repository.completeOwnEnrollment(id, null, enrollment.updatedAt.minusNanos(1000))
                    }
                    val note = if (index == 0) "Korisna radionica" else null
                    repository.completeOwnEnrollment(id, note, enrollment.updatedAt)
                    val completed = checkNotNull(repository.getOwnEnrollment(id))
                    assertEquals(EnrollmentStatus.COMPLETED, completed.status)
                    assertEquals(enrollment.createdAt, completed.createdAt)
                    assertEquals(note, completed.completionNote)
                    assertTrue(completed.updatedAt > enrollment.updatedAt)
                    expect(Reason.CLOSED) { repository.completeOwnEnrollment(id, "Ponovljen zahtev", completed.updatedAt) }
                    assertEquals(completed, repository.getOwnEnrollment(id))
                    assertEquals(ended, activities.getActivity(id))
                }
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
