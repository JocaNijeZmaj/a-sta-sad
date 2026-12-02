package rs.astasad.app.data.model

import java.time.Instant

data class PromoActivity(
    val id: String,
    val schoolId: String,
    val authorId: String,
    val title: String,
    val description: String,
    val type: ActivityType,
    val startsAt: Instant,
    val endsAt: Instant,
    val location: String,
    val capacity: Int,
    val costMinorUnits: Long,
    val status: ActivityStatus,
    val createdAt: Instant,
    val updatedAt: Instant,
    val visitCount: Int? = null,
    val reservedSeatCount: Int? = null,
    val timeSlots: List<ActivityTimeSlot> = emptyList()
)

data class ActivityTimeSlot(val id: String, val startsAt: Instant, val endsAt: Instant)

/** An empty stored list denotes an activity created before explicit scheduling. */
internal fun PromoActivity.scheduledTerms(): List<ActivityTimeSlot> =
    timeSlots.ifEmpty { listOf(ActivityTimeSlot("legacy", startsAt, endsAt)) }

internal const val MAX_ACTIVITY_TIME_SLOTS = 24

internal fun PromoActivity.knownReservations(): Int? = reservedSeatCount?.takeIf { it in 0..capacity }

internal fun UserProfile?.canCreateActivity(): Boolean =
    this != null && id.isNotBlank() && status == AccountStatus.ACTIVE &&
        (role == UserRole.ADMIN || (role == UserRole.PROFESSOR && !schoolId.isNullOrBlank()))

internal fun UserProfile.canManageActivity(activity: PromoActivity): Boolean =
    canCreateActivity() && (role == UserRole.ADMIN || schoolId == activity.schoolId)
