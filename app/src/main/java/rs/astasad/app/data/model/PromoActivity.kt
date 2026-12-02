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
    val reservedSeatCount: Int? = null
)

internal fun PromoActivity.knownReservations(): Int? = reservedSeatCount?.takeIf { it in 0..capacity }

internal fun UserProfile?.canCreateActivity(): Boolean =
    this != null && id.isNotBlank() && status == AccountStatus.ACTIVE &&
        (role == UserRole.ADMIN || (role == UserRole.PROFESSOR && !schoolId.isNullOrBlank()))

internal fun UserProfile.canManageActivity(activity: PromoActivity): Boolean =
    canCreateActivity() && (role == UserRole.ADMIN || schoolId == activity.schoolId)
