package rs.astasad.app.data.repository

import java.time.Instant
import rs.astasad.app.data.model.Enrollment

/**
 * Self-service operations resolve the student from the authenticated session.
 * The backend validates ownership, eligibility, capacity, and status transitions.
 */
interface EnrollmentRepository {
    val isAvailable: Boolean get() = true

    suspend fun getOwnEnrollment(activityId: String): Enrollment?
    suspend fun listOwnEnrollments(): List<Enrollment> = listOwnEnrollmentPage().items
    suspend fun listOwnEnrollmentPage(after: EnrollmentCursor? = null): EnrollmentPage
    suspend fun applyToActivity(activityId: String): Enrollment
    suspend fun cancelOwnEnrollment(activityId: String, reason: String, revision: Instant)
    suspend fun completeOwnEnrollment(activityId: String, note: String?, revision: Instant)

    /** Participant management requires admin or school-scoped professor authorization. */
    suspend fun listParticipants(activityId: String): List<Enrollment> =
        listParticipantPage(activityId).items.map(RosterParticipant::enrollment)
    suspend fun listParticipantPage(activityId: String, after: EnrollmentCursor? = null): RosterPage
    suspend fun getParticipant(activityId: String, studentId: String): RosterParticipant?
    suspend fun lookupParticipant(activityId: String, email: String): ParticipantIdentity?
    suspend fun addParticipant(activityId: String, studentId: String): Enrollment
    suspend fun removeParticipant(activityId: String, studentId: String, revision: Instant)

    suspend fun createRosterInvitation(activityId: String): RosterInvitation = invitationsUnavailable()
    suspend fun inspectRosterInvitation(activityId: String, code: String): ParticipantIdentity = invitationsUnavailable()
    suspend fun redeemRosterInvitation(activityId: String, code: String): Unit = invitationsUnavailable()
    suspend fun wasRosterInvitationRedeemed(activityId: String, code: String): Boolean = invitationsUnavailable()
}

private fun invitationsUnavailable(): Nothing = throw EnrollmentFailure(EnrollmentFailure.Reason.UNAVAILABLE)

internal fun validRosterCode(code: String): Boolean = code.length == 32 && code.all { it in '0'..'9' || it in 'a'..'f' }

data class RosterInvitation(val code: String, val expiresAt: Instant)

data class EnrollmentCursor(val id: String, val updatedAt: Instant)
data class EnrollmentPage(val items: List<Enrollment>, val next: EnrollmentCursor? = null)

data class ParticipantIdentity(val studentId: String, val displayName: String)
data class RosterParticipant(val enrollment: Enrollment, val displayName: String?)
data class RosterPage(val items: List<RosterParticipant>, val next: EnrollmentCursor? = null)
