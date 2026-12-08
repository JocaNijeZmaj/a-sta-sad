package rs.astasad.app.data.repository

import java.time.Instant
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityTimeSlot
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.PromoActivity

/** Activity writes require administrator or school-scoped professor authorization. */
interface ActivityRepository {
    /** Returns only activities visible to the caller, even when a status filter is supplied. */
    suspend fun listActivities(filter: ActivityFilter = ActivityFilter()): List<PromoActivity>
    /** Use the same filter and order when advancing a cursor. Search applies within each page. */
    suspend fun listActivityPage(
        filter: ActivityFilter,
        order: ActivityOrder = ActivityOrder.ASCENDING,
        after: ActivityCursor? = null
    ): ActivityPage
    suspend fun getActivity(activityId: String): PromoActivity?

    /**
     * The authenticated session supplies the author and a professor's school. An explicit target
     * selects the school for admins and must match the current assignment for professors.
     */
    suspend fun createActivity(details: ActivityDetails, targetSchoolId: String? = null): PromoActivity

    /** If supplied, the revision must match the document inside the write transaction. */
    suspend fun updateActivity(activityId: String, details: ActivityDetails, expectedUpdatedAt: Instant? = null)
    /** Persist a nonempty schedule and its activity-level interval in one trusted write. */
    suspend fun updateActivitySchedule(
        activityId: String, slots: List<ActivityTimeSlot>, expectedUpdatedAt: Instant
    ) {
        throw ActivityFailure(ActivityFailure.Reason.CONFIGURATION_UNAVAILABLE, activityId)
    }

    suspend fun cancelActivity(activityId: String, expectedUpdatedAt: Instant? = null)
    suspend fun removeActivity(activityId: String, expectedUpdatedAt: Instant? = null)
}

enum class ActivityOrder { ASCENDING, DESCENDING }

data class ActivityCursor(val startsAt: Instant, val id: String)

data class ActivityPage(val activities: List<PromoActivity>, val nextCursor: ActivityCursor? = null)

internal fun PromoActivity.matchesActivitySearch(term: String): Boolean =
    title.contains(term, ignoreCase = true) || description.contains(term, ignoreCase = true)

internal fun List<PromoActivity>.searchActivityPage(search: String?): List<PromoActivity> {
    val term = search.orEmpty().trim()
    return if (term.isEmpty()) this else filter { it.matchesActivitySearch(term) }
}

data class ActivityFilter(
    val search: String? = null,
    val schoolId: String? = null,
    val type: ActivityType? = null,
    val startsFrom: Instant? = null,
    val startsBefore: Instant? = null,
    val status: ActivityStatus? = null
)

data class ActivityDetails(
    val title: String,
    val description: String,
    val type: ActivityType,
    val startsAt: Instant,
    val endsAt: Instant,
    val location: String,
    val capacity: Int,
    val costMinorUnits: Long
)
