package rs.astasad.app.data.repository.firebase

import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import java.time.Instant
import java.time.temporal.ChronoUnit
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityTimeSlot
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.MAX_ACTIVITY_TIME_SLOTS
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.model.canManageActivity
import rs.astasad.app.data.repository.ActivityDetails
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.ActivityFailure.Reason
import rs.astasad.app.data.repository.ActivityFilter

internal fun decodeActivity(id: String, data: Map<String, Any?>): PromoActivity {
    fun malformed(): Nothing = throw ActivityFailure(Reason.MALFORMED_DOCUMENT, id)
    fun text(field: String) = (data[field] as? String)?.takeIf { it.isNotBlank() } ?: malformed()
    fun timestamp(field: String) = (data[field] as? Timestamp)?.toInstant() ?: malformed()
    fun integer(field: String) = data[field] as? Long ?: malformed()
    fun count(value: Long) = value.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt() ?: malformed()

    val schoolId = text("schoolId")
    val authorId = text("authorId")
    val type = ActivityType.entries.firstOrNull { it.name == data["type"] } ?: malformed()
    val status = ActivityStatus.entries.firstOrNull { it.name == data["status"] } ?: malformed()
    val startsAt = timestamp("startsAt")
    val endsAt = timestamp("endsAt")
    val createdAt = timestamp("createdAt")
    val updatedAt = timestamp("updatedAt")
    val capacity = count(integer("capacity"))
    val reserved = count(integer("reservedSeatCount"))
    val cost = integer("cost")
    val visits = if (data["visitCount"] == null) null else count(integer("visitCount"))
    if (!validCatalogId(schoolId) || !validCatalogId(authorId) || startsAt >= endsAt ||
        updatedAt < createdAt || capacity == 0 || reserved > capacity || cost < 0
    ) malformed()

    val slots = if (data.containsKey("timeSlots")) {
        val raw = data["timeSlots"] as? List<*> ?: malformed()
        if (raw.size !in 1..MAX_ACTIVITY_TIME_SLOTS) malformed()
        val terms = raw.map {
            val item = it as? Map<*, *> ?: malformed()
            if (item.keys != setOf("id", "startsAt", "endsAt")) malformed()
            val slotId = (item["id"] as? String)?.takeIf(::validCatalogId) ?: malformed()
            val slotStart = (item["startsAt"] as? Timestamp)?.toInstant() ?: malformed()
            val slotEnd = (item["endsAt"] as? Timestamp)?.toInstant() ?: malformed()
            if (slotStart >= slotEnd) malformed()
            ActivityTimeSlot(slotId, slotStart, slotEnd)
        }
        if (terms.map { it.id }.toSet().size != terms.size ||
            terms.zipWithNext().any { (first, second) -> first.endsAt > second.startsAt } ||
            terms.first().startsAt != startsAt || terms.last().endsAt != endsAt
        ) malformed()
        terms
    } else emptyList()

    return PromoActivity(
        id = id, schoolId = schoolId, authorId = authorId, title = text("title"),
        description = text("description"), type = type, startsAt = startsAt, endsAt = endsAt,
        location = text("location"), capacity = capacity, costMinorUnits = cost,
        status = status, createdAt = createdAt, updatedAt = updatedAt, visitCount = visits,
        reservedSeatCount = reserved, timeSlots = slots
    )
}

internal fun validatedActivitySchedule(activityId: String, slots: List<ActivityTimeSlot>): List<ActivityTimeSlot> {
    if (slots.size !in 1..MAX_ACTIVITY_TIME_SLOTS || slots.map { it.id }.toSet().size != slots.size ||
        slots.any {
            !validCatalogId(it.id) || it.startsAt >= it.endsAt ||
                it.startsAt.nano % 1_000 != 0 || it.endsAt.nano % 1_000 != 0
        }
    ) throw ActivityFailure(Reason.INVALID_SCHEDULE, activityId)

    val ordered = slots.sortedBy { it.startsAt }
    if (ordered.zipWithNext().any { (prior, next) -> prior.endsAt > next.startsAt }) {
        throw ActivityFailure(Reason.OVERLAPPING_SLOTS, activityId)
    }
    return ordered
}

internal fun ActivityDetails.activityFields(): Map<String, Any> {
    val start = startsAt.truncatedTo(ChronoUnit.MICROS)
    val end = endsAt.truncatedTo(ChronoUnit.MICROS)
    if (title.isBlank() || description.isBlank() || location.isBlank() || start >= end ||
        capacity <= 0 || costMinorUnits < 0
    ) throw ActivityFailure(Reason.INVALID_INPUT)

    return mapOf(
        "title" to title, "description" to description, "type" to type.name,
        "startsAt" to start.firestoreActivityTime(), "endsAt" to end.firestoreActivityTime(),
        "location" to location, "capacity" to capacity.toLong(), "cost" to costMinorUnits
    )
}

internal fun activityCreateFields(details: Map<String, Any>, schoolId: String, authorId: String): Map<String, Any> =
    details + mapOf(
        "schoolId" to schoolId, "authorId" to authorId, "status" to ActivityStatus.PUBLISHED.name,
        "reservedSeatCount" to 0L, "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp()
    )

internal fun activitySchool(profile: UserProfile, targetSchoolId: String?): String {
    if (profile.status != AccountStatus.ACTIVE) throw ActivityFailure(Reason.PERMISSION_DENIED)
    // FB-12 must verify the same assignment and author against the authenticated request.
    return when (profile.role) {
        UserRole.ADMIN -> targetSchoolId ?: throw ActivityFailure(Reason.INVALID_INPUT)
        UserRole.PROFESSOR -> {
            val assigned = profile.schoolId ?: throw ActivityFailure(Reason.MALFORMED_DOCUMENT, profile.id)
            if (targetSchoolId != null && targetSchoolId != assigned) throw ActivityFailure(Reason.PERMISSION_DENIED)
            assigned
        }
        UserRole.STUDENT, UserRole.HIGHSCHOOL_STUDENT -> throw ActivityFailure(Reason.PERMISSION_DENIED)
    }
}

internal fun PromoActivity.requireActivityMutation(manager: UserProfile, expectedUpdatedAt: Instant?) {
    if (!manager.canManageActivity(this)) throw ActivityFailure(Reason.PERMISSION_DENIED, id)
    if (expectedUpdatedAt != null && updatedAt != expectedUpdatedAt) throw ActivityFailure(Reason.STALE_ACTIVITY, id)
}

internal fun PromoActivity.activityEdits(details: Map<String, Any>, capacity: Int): Map<String, Any> {
    if (status == ActivityStatus.REMOVED) throw ActivityFailure(Reason.INVALID_STATUS_TRANSITION, id)
    val reservations = reservedSeatCount ?: throw ActivityFailure(Reason.MALFORMED_DOCUMENT, id)
    if (capacity < reservations) throw ActivityFailure(Reason.CAPACITY_BELOW_RESERVATIONS, id)
    return details
}

internal fun activityStatusChange(activity: PromoActivity, requested: ActivityStatus): Map<String, Any> {
    if (activity.status == requested) return emptyMap()
    if (activity.status == ActivityStatus.REMOVED ||
        (requested != ActivityStatus.CANCELLED && requested != ActivityStatus.REMOVED)
    ) throw ActivityFailure(Reason.INVALID_STATUS_TRANSITION, activity.id)
    return mapOf("status" to requested.name)
}

internal data class ActivityQuery(
    val status: ActivityStatus,
    val schoolId: String?,
    val type: ActivityType?,
    val startsFrom: Timestamp?,
    val startsBefore: Timestamp?
)

internal fun ActivityFilter.activityQuery(): ActivityQuery {
    schoolId?.let(::requireActivityId)
    if (startsFrom != null && startsBefore != null && startsFrom > startsBefore) {
        throw ActivityFailure(Reason.INVALID_INPUT)
    }
    return ActivityQuery(
        status ?: ActivityStatus.PUBLISHED, schoolId, type,
        startsFrom?.firestoreActivityTime(roundUp = true), startsBefore?.firestoreActivityTime(roundUp = true)
    )
}

internal fun requireActivityId(id: String) {
    if (!validCatalogId(id)) throw ActivityFailure(Reason.INVALID_INPUT)
}

internal fun Instant.firestoreActivityTime(roundUp: Boolean = false): Timestamp {
    // Stored timestamps have microsecond precision. Ceiling preserves both >= and < query bounds.
    val firestoreSeconds = -62_135_596_800L..253_402_300_799L
    if (epochSecond !in firestoreSeconds) throw ActivityFailure(Reason.INVALID_INPUT)
    val remainder = nano % 1_000
    val time = if (roundUp && remainder != 0) plusNanos(1_000L - remainder) else this
    if (time.epochSecond !in firestoreSeconds) throw ActivityFailure(Reason.INVALID_INPUT)
    return Timestamp(time.epochSecond, time.nano)
}
