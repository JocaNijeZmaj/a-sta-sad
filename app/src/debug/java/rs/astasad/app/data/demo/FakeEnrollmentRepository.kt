package rs.astasad.app.data.demo

import java.time.Instant
import rs.astasad.app.data.model.Enrollment
import rs.astasad.app.data.repository.EnrollmentRepository
import rs.astasad.app.data.repository.EnrollmentCursor
import rs.astasad.app.data.repository.EnrollmentPage
import rs.astasad.app.data.repository.ParticipantIdentity
import rs.astasad.app.data.repository.RosterPage
import rs.astasad.app.data.repository.RosterParticipant

internal class FakeEnrollmentRepository(private val demoUserId: String) : EnrollmentRepository {
    override suspend fun listOwnEnrollmentPage(after: EnrollmentCursor?): EnrollmentPage {
        val ordered = DemoData.enrollments.filter { it.studentId == demoUserId }
            .sortedWith(compareByDescending(Enrollment::updatedAt).thenByDescending(Enrollment::id))
        val remaining = if (after == null) ordered else ordered.filter {
            it.updatedAt < after.updatedAt || (it.updatedAt == after.updatedAt && it.id < after.id)
        }
        val page = remaining.take(DEMO_PAGE_SIZE)
        val next = if (remaining.size > page.size) page.last().let { EnrollmentCursor(it.id, it.updatedAt) } else null
        return EnrollmentPage(page, next)
    }

    override suspend fun getOwnEnrollment(activityId: String): Enrollment? =
        DemoData.enrollments.firstOrNull { it.studentId == demoUserId && it.activityId == activityId }

    override suspend fun applyToActivity(activityId: String): Enrollment = unsupportedDemoOperation()
    override suspend fun cancelOwnEnrollment(activityId: String, reason: String, revision: Instant): Unit = unsupportedDemoOperation()
    override suspend fun completeOwnEnrollment(activityId: String, note: String?, revision: Instant): Unit = unsupportedDemoOperation()

    override suspend fun listParticipantPage(activityId: String, after: EnrollmentCursor?): RosterPage = unsupportedDemoOperation()
    override suspend fun getParticipant(activityId: String, studentId: String): RosterParticipant? = unsupportedDemoOperation()
    override suspend fun lookupParticipant(activityId: String, email: String): ParticipantIdentity? = unsupportedDemoOperation()
    override suspend fun addParticipant(activityId: String, studentId: String): Enrollment = unsupportedDemoOperation()
    override suspend fun removeParticipant(activityId: String, studentId: String, revision: Instant): Unit = unsupportedDemoOperation()
}
