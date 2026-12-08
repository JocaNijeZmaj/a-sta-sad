package rs.astasad.app.data.repository.firebase

import com.google.firebase.Timestamp
import rs.astasad.app.data.model.Enrollment
import rs.astasad.app.data.model.EnrollmentStatus
import rs.astasad.app.data.repository.EnrollmentFailure
import rs.astasad.app.data.repository.RosterParticipant

internal fun decodeEnrollmentDocument(
    id: String, fields: Map<String, Any?>?, uid: String, expectedActivityId: String? = null
): Enrollment {
    fun invalid(): Nothing = throw EnrollmentFailure(EnrollmentFailure.Reason.INVALID_DATA)
    val row = fields ?: invalid()
    val activityId = (row["activityId"] as? String)?.takeIf(::validCatalogId) ?: invalid()
    if (row["studentId"] != uid || (expectedActivityId != null && expectedActivityId != activityId) ||
        id != canonicalEnrollmentId(activityId, uid)
    ) invalid()
    val status = EnrollmentStatus.entries.firstOrNull { it.name == row["status"] } ?: invalid()
    val createdAt = (row["createdAt"] as? Timestamp)?.toInstant() ?: invalid()
    val updatedAt = (row["updatedAt"] as? Timestamp)?.toInstant() ?: invalid()
    if (updatedAt < createdAt) invalid()
    fun note(key: String): String? = row[key]?.let { it as? String ?: invalid() }
    return Enrollment(id, activityId, uid, status, createdAt, updatedAt, note("cancellationReason"), note("completionNote"))
}

internal fun decodeRosterParticipant(
    id: String, fields: Map<String, Any?>?, activityId: String, expectedStudentId: String? = null
): RosterParticipant {
    val uid = expectedStudentId ?: fields?.get("studentId") as? String
        ?: throw EnrollmentFailure(EnrollmentFailure.Reason.INVALID_DATA)
    if (!validCatalogId(uid)) throw EnrollmentFailure(EnrollmentFailure.Reason.INVALID_DATA)
    val enrollment = decodeEnrollmentDocument(id, fields, uid, activityId)
    val name = (fields?.get("participantDisplayName") as? String)?.takeIf { it.length <= 100 }
        ?.trim()?.takeIf(String::isNotEmpty)
    return RosterParticipant(enrollment, name)
}
