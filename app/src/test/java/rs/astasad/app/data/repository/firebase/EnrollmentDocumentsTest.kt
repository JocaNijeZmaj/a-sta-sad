package rs.astasad.app.data.repository.firebase

import com.google.firebase.Timestamp
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import rs.astasad.app.data.model.EnrollmentStatus
import rs.astasad.app.data.repository.EnrollmentFailure

class EnrollmentDocumentsTest {
    private val activityId = "radionica-č"
    private val uid = "student-01"
    private val id = canonicalEnrollmentId(activityId, uid)
    private val row = mapOf(
        "activityId" to activityId, "studentId" to uid, "status" to "CANCELLED",
        "createdAt" to Timestamp(1_796_688_000, 123_456_000),
        "updatedAt" to Timestamp(1_796_688_001, 987_654_000),
        "cancellationReason" to "Promena rasporeda."
    )

    @Test
    fun decodesCanonicalSeedShapeAndPreservesRevisionAndNotes() {
        val cancelled = decodeEnrollmentDocument(id, row, uid, activityId)
        assertEquals(EnrollmentStatus.CANCELLED, cancelled.status)
        assertEquals(Instant.ofEpochSecond(1_796_688_001, 987_654_000), cancelled.updatedAt)
        assertEquals("Promena rasporeda.", cancelled.cancellationReason)
        assertNull(cancelled.completionNote)

        val completed = decodeEnrollmentDocument(id, row - "cancellationReason" +
            mapOf("status" to "COMPLETED", "completionNote" to "Utisci sa radionice."), uid)
        assertEquals(EnrollmentStatus.COMPLETED, completed.status)
        assertEquals("Utisci sa radionice.", completed.completionNote)
    }

    @Test
    fun rejectsWrongOwnerOrKeyAndMalformedStoredValues() {
        val cases = listOf(
            row + ("studentId" to "another"),
            row + ("status" to "OTHER"),
            row + ("updatedAt" to Timestamp(1, 0)),
            row + ("completionNote" to 7),
            row - "createdAt",
            null
        )
        for (invalid in cases) assertInvalid { decodeEnrollmentDocument(id, invalid, uid) }
        assertInvalid { decodeEnrollmentDocument("alternate-id", row, uid) }
        assertInvalid { decodeEnrollmentDocument(id, row, uid, "another-activity") }
    }

    @Test
    fun rosterUsesOnlyTheOptionalNameSnapshotAndChecksEnrollmentScope() {
        val named = decodeRosterParticipant(id, row + ("participantDisplayName" to "  Demo Student "), activityId)
        assertEquals("Demo Student", named.displayName)
        assertEquals(EnrollmentStatus.CANCELLED, named.enrollment.status)
        assertEquals(Instant.ofEpochSecond(1_796_688_001, 987_654_000), named.enrollment.updatedAt)
        assertNull(decodeRosterParticipant(id, row + ("email" to "private@example.invalid"), activityId).displayName)
        assertNull(decodeRosterParticipant(id, row + ("participantDisplayName" to 123), activityId).displayName)
        assertInvalid { decodeRosterParticipant(id, row, activityId, "another-student") }
        assertInvalid { decodeRosterParticipant(id, row, "another-activity") }
    }

    @Test
    fun distinguishesRejectedTransactionsFromUncertainOutcomes() {
        val cases = mapOf(
            "PERMISSION_DENIED" to EnrollmentFailure.Reason.ACCESS,
            "ABORTED" to EnrollmentFailure.Reason.CONFLICT,
            "ALREADY_EXISTS" to EnrollmentFailure.Reason.ALREADY_ENROLLED,
            "UNAVAILABLE" to EnrollmentFailure.Reason.OUTCOME_UNKNOWN,
            "DEADLINE_EXCEEDED" to EnrollmentFailure.Reason.OUTCOME_UNKNOWN,
            "INTERNAL" to EnrollmentFailure.Reason.OUTCOME_UNKNOWN
        )
        for ((code, reason) in cases) assertEquals(reason, enrollmentTransactionFailureReason(code))
    }

    private fun assertInvalid(decode: () -> Unit) {
        assertEquals(EnrollmentFailure.Reason.INVALID_DATA, assertThrows(EnrollmentFailure::class.java, decode).reason)
    }
}
