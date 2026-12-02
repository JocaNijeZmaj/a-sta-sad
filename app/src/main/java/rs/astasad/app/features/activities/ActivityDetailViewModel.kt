package rs.astasad.app.features.activities

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import rs.astasad.app.R
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.model.knownReservations
import rs.astasad.app.data.model.canManageActivity
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.SchoolRepository

internal sealed interface ActivityDetailState {
    data object Loading : ActivityDetailState
    data object NotFound : ActivityDetailState
    data class Error(val messageId: Int) : ActivityDetailState
    data class Content(val details: ActivityDetailContent) : ActivityDetailState
}

internal data class ActivityDetailContent(
    val activity: PromoActivity,
    val schoolName: String?,
    val organizerName: String?,
    val reservations: Int?,
    val unreservedSeats: Int?,
    val enrollmentMessageId: Int?,
    val canEdit: Boolean
)

internal class ActivityDetailViewModel(
    private val activityId: String,
    private val viewer: UserProfile,
    private val activities: ActivityRepository,
    private val schools: SchoolRepository,
    private val clock: Clock = Clock.systemUTC()
) : ViewModel() {
    private val _state = MutableStateFlow<ActivityDetailState>(ActivityDetailState.Loading)
    val state = _state.asStateFlow()
    private var request: Job? = null

    init { load() }

    fun retry() {
        if (_state.value is ActivityDetailState.Error || _state.value == ActivityDetailState.NotFound) load()
    }

    private fun load() {
        if (request?.isActive == true) return
        _state.value = ActivityDetailState.Loading
        request = viewModelScope.launch { _state.value = fetchDetails() }
    }

    private suspend fun fetchDetails(): ActivityDetailState {
        if (viewer.status != AccountStatus.ACTIVE) return ActivityDetailState.Error(R.string.activity_detail_error_access)
        return try {
            val activity = withTimeout(15_000) { activities.getActivity(activityId) }
                ?: return ActivityDetailState.NotFound
            val manager = viewer.canManageActivity(activity)
            if (activity.id != activityId || (activity.status != ActivityStatus.PUBLISHED && !manager)) {
                return ActivityDetailState.Error(R.string.activity_detail_error_access)
            }
            val school = schools.activitySchoolName(activity.schoolId)
            ActivityDetailState.Content(activityDetailContent(activity, school, viewer, manager, clock.instant()))
        } catch (_: TimeoutCancellationException) {
            ActivityDetailState.Error(R.string.activity_detail_error_network)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ActivityFailure) {
            when (failure.reason) {
                ActivityFailure.Reason.NOT_FOUND -> ActivityDetailState.NotFound
                ActivityFailure.Reason.PERMISSION_DENIED, ActivityFailure.Reason.UNAUTHENTICATED ->
                    ActivityDetailState.Error(R.string.activity_detail_error_access)
                ActivityFailure.Reason.UNAVAILABLE -> ActivityDetailState.Error(R.string.activity_detail_error_network)
                ActivityFailure.Reason.CONFIGURATION_UNAVAILABLE -> ActivityDetailState.Error(R.string.activities_error_configuration)
                ActivityFailure.Reason.MALFORMED_DOCUMENT -> ActivityDetailState.Error(R.string.activity_detail_error_data)
                else -> ActivityDetailState.Error(R.string.activity_detail_error_generic)
            }
        } catch (_: Exception) {
            ActivityDetailState.Error(R.string.activity_detail_error_generic)
        }
    }
}

private fun activityDetailContent(
    activity: PromoActivity,
    school: String?,
    viewer: UserProfile,
    manager: Boolean,
    now: Instant
): ActivityDetailContent {
    val reservations = activity.knownReservations()
    val seats = reservations?.let { activity.capacity - it }
    val enrollmentMessage = if (viewer.role == UserRole.STUDENT) {
        when {
            activity.status != ActivityStatus.PUBLISHED || !activity.startsAt.isAfter(now) ->
                R.string.activity_detail_enrollment_closed
            seats == null -> R.string.activity_detail_enrollment_unknown
            seats == 0 -> R.string.activity_full
            else -> R.string.activity_detail_enrollment_open
        }
    } else null
    return ActivityDetailContent(
        activity = activity,
        schoolName = school,
        organizerName = viewer.displayName.takeIf { viewer.id == activity.authorId && it.isNotBlank() },
        reservations = reservations,
        unreservedSeats = seats,
        enrollmentMessageId = enrollmentMessage,
        canEdit = manager && activity.status != ActivityStatus.REMOVED
    )
}
