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
    suspend fun listParticipants(activityId: String): List<Enrollment>
    suspend fun addParticipant(activityId: String, studentId: String): Enrollment
    suspend fun removeParticipant(activityId: String, studentId: String)
}

data class EnrollmentCursor(val id: String, val updatedAt: Instant)
data class EnrollmentPage(val items: List<Enrollment>, val next: EnrollmentCursor? = null)
