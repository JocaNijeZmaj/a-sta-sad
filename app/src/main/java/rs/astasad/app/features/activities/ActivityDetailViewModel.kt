package rs.astasad.app.features.activities

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import rs.astasad.app.R
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.Enrollment
import rs.astasad.app.data.model.EnrollmentStatus
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.canManageOwnEnrollments
import rs.astasad.app.data.model.knownReservations
import rs.astasad.app.data.model.canManageActivity
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.SchoolRepository
import rs.astasad.app.data.repository.EnrollmentFailure
import rs.astasad.app.data.repository.EnrollmentFailure.Reason
import rs.astasad.app.data.repository.EnrollmentRepository
import rs.astasad.app.data.repository.RosterInvitation

internal data class ActivityInvitationUi(
    val invitation: RosterInvitation? = null,
    val generating: Boolean = false,
    val expired: Boolean = false,
    val errorId: Int? = null
)

internal sealed interface ActivityDetailState {
    data object Loading : ActivityDetailState
    data object NotFound : ActivityDetailState
    data class Error(val messageId: Int) : ActivityDetailState
    data class Content(val details: ActivityDetailContent) : ActivityDetailState
    data class RestrictedEnrollment(val enrollment: ActivityEnrollmentUi) : ActivityDetailState
}

internal data class ActivityDetailContent(
    val activity: PromoActivity,
    val schoolName: String?,
    val organizerName: String?,
    val reservations: Int?,
    val unreservedSeats: Int?,
    val canEdit: Boolean,
    val enrollment: ActivityEnrollmentUi? = null,
    val canManageRoster: Boolean = false
)

internal data class ActivityEnrollmentUi(
    val record: Enrollment? = null,
    val canApply: Boolean = false,
    val canCancel: Boolean = false,
    val canComplete: Boolean = false,
    val busy: Boolean = false,
    val pendingStatus: EnrollmentStatus? = null,
    val messageId: Int? = null,
    val errorId: Int? = null,
    val canCheck: Boolean = false
) {
    val submitting get() = pendingStatus != null
}

internal enum class OwnEnrollmentAction(val target: EnrollmentStatus) {
    CANCEL(EnrollmentStatus.CANCELLED),
    COMPLETE(EnrollmentStatus.COMPLETED)
}

internal class ActivityDetailViewModel(
    private val activityId: String,
    private val viewer: UserProfile,
    private val activities: ActivityRepository,
    private val schools: SchoolRepository,
    private val enrollments: EnrollmentRepository,
    private val clock: Clock = Clock.systemUTC()
) : ViewModel() {
    private val _state = MutableStateFlow<ActivityDetailState>(ActivityDetailState.Loading)
    val state = _state.asStateFlow()
    private val _invitation = MutableStateFlow(ActivityInvitationUi())
    val invitation = _invitation.asStateFlow()
    private var invitationExpiry: Job? = null
    private var request: Job? = null
    private var completionClock: Job? = null

    init { load() }

    fun refreshDetails() = load()

    fun generateInvitation() {
        if (!eligibleViewer() || _state.value.enrollmentPanel()?.canApply != true || _invitation.value.generating) return
        invitationExpiry?.cancel()
        _invitation.value = ActivityInvitationUi(generating = true)
        viewModelScope.launch {
            try {
                val code = withTimeout(22_000) { enrollments.createRosterInvitation(activityId) }
                _invitation.value = ActivityInvitationUi(invitation = code)
                invitationExpiry = viewModelScope.launch {
                    delay(Duration.between(clock.instant(), code.expiresAt).toMillis().coerceAtLeast(0))
                    _invitation.value = ActivityInvitationUi(expired = true)
                }
            } catch (_: TimeoutCancellationException) {
                _invitation.value = ActivityInvitationUi(errorId = R.string.activity_enrollment_network)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: EnrollmentFailure) {
                _invitation.value = ActivityInvitationUi(errorId = failure.reason.messageId())
            } catch (_: Exception) {
                _invitation.value = ActivityInvitationUi(errorId = R.string.activity_enrollment_failure)
            }
        }
    }

    fun retry() {
        if (_state.value is ActivityDetailState.Error || _state.value == ActivityDetailState.NotFound) load()
    }

    fun checkEnrollment() {
        val current = _state.value
        val previous = (current as? ActivityDetailState.Content)?.details
        val panel = current.enrollmentPanel() ?: return
        if (!eligibleViewer() || !enrollments.isAvailable || request?.isActive == true) return
        show(previous, ActivityEnrollmentUi(record = panel.record, busy = true))
        request = viewModelScope.launch { refreshEnrollment(previous) }
    }

    fun changeEnrollment(action: OwnEnrollmentAction, text: String) {
        val current = _state.value
        val previous = (current as? ActivityDetailState.Content)?.details
        val panel = current.enrollmentPanel() ?: return
        val record = panel.record ?: return
        if (!eligibleViewer() || !enrollments.isAvailable || request?.isActive == true) return
        val note = text.trim()
        if (note.length > 1_000 || (action == OwnEnrollmentAction.CANCEL && note.isEmpty())) return
        val allowed = when (action) {
            OwnEnrollmentAction.CANCEL -> panel.canCancel
            OwnEnrollmentAction.COMPLETE -> panel.canComplete &&
                previous?.activity?.completionOpen(clock.instant()) == true
        }
        if (!allowed) return

        submit(previous, record, action.target) {
            when (action) {
                OwnEnrollmentAction.CANCEL -> enrollments.cancelOwnEnrollment(activityId, note, record.updatedAt)
                OwnEnrollmentAction.COMPLETE -> enrollments.completeOwnEnrollment(
                    activityId, note.ifEmpty { null }, record.updatedAt
                )
            }
            null
        }
    }

    fun enroll() {
        val previous = (_state.value as? ActivityDetailState.Content)?.details ?: return
        if (previous.enrollment?.canApply != true || !eligibleViewer() || request?.isActive == true) return
        if (!previous.activity.enrollmentOpen(clock.instant())) {
            show(previous, previous.enrollment.copy(canApply = false, messageId = R.string.activity_detail_enrollment_closed))
            return
        }

        submit(previous, previous.enrollment.record, EnrollmentStatus.ACTIVE) {
            validatedEnrollment(enrollments.applyToActivity(activityId)).also {
                if (it.status != EnrollmentStatus.ACTIVE) throw EnrollmentFailure(Reason.OUTCOME_UNKNOWN)
            }
        }
    }

    private fun submit(
        previous: ActivityDetailContent?,
        record: Enrollment?,
        target: EnrollmentStatus,
        mutation: suspend () -> Enrollment?
    ) {
        show(previous, ActivityEnrollmentUi(record = record, busy = true, pendingStatus = target))
        request = viewModelScope.launch {
            var failure: Reason? = null
            val confirmed = try {
                withTimeout(25_000) { mutation() }
            } catch (_: TimeoutCancellationException) {
                failure = Reason.OUTCOME_UNKNOWN
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: EnrollmentFailure) {
                failure = problem.reason
                null
            } catch (_: Exception) {
                failure = Reason.OUTCOME_UNKNOWN
                null
            }
            refreshEnrollment(previous, confirmed, failure, target)
        }
    }

    private fun eligibleViewer() = viewer.canManageOwnEnrollments()

    private fun load() {
        if (request?.isActive == true) return
        _state.value = ActivityDetailState.Loading
        request = viewModelScope.launch {
            val state = fetchDetails()
            if (state is ActivityDetailState.Content && eligibleViewer()) {
                if (!enrollments.isAvailable) {
                    show(state.details, ActivityEnrollmentUi(errorId = R.string.activity_enrollment_unavailable))
                } else {
                    show(state.details, ActivityEnrollmentUi(busy = true))
                    show(state.details, readEnrollment(state.details))
                }
            } else if (eligibleViewer() && enrollments.isAvailable && state.canShowOwnedEnrollment()) {
                val panel = readEnrollment(null)
                if (panel.record != null) show(null, panel)
                else _state.value = state
            } else _state.value = state
        }
    }

    private suspend fun refreshEnrollment(
        previous: ActivityDetailContent?,
        confirmed: Enrollment? = null,
        failure: Reason? = null,
        target: EnrollmentStatus? = null
    ) {
        val current = fetchDetails()
        when {
            current is ActivityDetailState.Content ->
                show(current.details, readEnrollment(current.details, confirmed, failure, target))
            current is ActivityDetailState.Error && current.messageId == R.string.activity_detail_error_network && previous != null -> {
                val stale = previous.copy(reservations = null, unreservedSeats = null)
                show(stale, readEnrollment(stale, confirmed, failure, target, refreshFailed = true))
            }
            current.canShowOwnedEnrollment() || previous == null -> {
                val panel = readEnrollment(null, confirmed, failure, target)
                if (panel.record != null || panel.errorId != null && previous == null) show(null, panel)
                else _state.value = current
            }
            else -> _state.value = current
        }
    }

    private suspend fun readEnrollment(
        details: ActivityDetailContent?,
        confirmed: Enrollment? = null,
        writeFailure: Reason? = null,
        target: EnrollmentStatus? = null,
        refreshFailed: Boolean = false
    ): ActivityEnrollmentUi {
        val uncertain = writeFailure == Reason.OUTCOME_UNKNOWN || writeFailure == Reason.ALREADY_ENROLLED ||
            writeFailure == Reason.NETWORK || (target != null && writeFailure == null)
        try {
            val record = confirmed ?: withTimeout(22_000) {
                enrollments.getOwnEnrollment(activityId)?.let(::validatedEnrollment)
            }
            val targetReached = target != null && record?.status == target
            val active = record?.status == EnrollmentStatus.ACTIVE
            val open = details?.activity?.enrollmentOpen(clock.instant()) == true
            val remaining = details?.unreservedSeats
            val error = when {
                uncertain && !targetReached -> R.string.activity_enrollment_uncertain
                refreshFailed -> R.string.activity_enrollment_capacity_refresh
                writeFailure != null && !targetReached -> writeFailure.messageId()
                else -> null
            }
            val message = when {
                active -> R.string.activity_enrollment_active
                record?.status == EnrollmentStatus.COMPLETED -> R.string.activity_enrollment_completed
                record?.status == EnrollmentStatus.CANCELLED -> R.string.activity_enrollment_cancelled
                !open -> R.string.activity_detail_enrollment_closed
                remaining == null -> R.string.activity_detail_enrollment_unknown
                remaining == 0 -> R.string.activity_full
                else -> null
            }
            return ActivityEnrollmentUi(
                record = record,
                canApply = error == null && !active && record?.status != EnrollmentStatus.COMPLETED &&
                    open && (remaining ?: 0) > 0,
                canCancel = error == null && active,
                canComplete = error == null && active && details?.activity?.completionOpen(clock.instant()) == true,
                messageId = message,
                errorId = error.takeUnless { it == message },
                canCheck = error != null || (details != null && remaining == null)
            )
        } catch (_: TimeoutCancellationException) {
            return readFailure(if (uncertain) Reason.OUTCOME_UNKNOWN else Reason.NETWORK)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: EnrollmentFailure) {
            return readFailure(if (uncertain && failure.reason == Reason.NETWORK) Reason.OUTCOME_UNKNOWN else failure.reason)
        } catch (_: Exception) {
            return readFailure(if (uncertain) Reason.OUTCOME_UNKNOWN else Reason.UNEXPECTED)
        }
    }

    private fun readFailure(reason: Reason) =
        ActivityEnrollmentUi(errorId = reason.messageId(), canCheck = reason != Reason.UNAVAILABLE)

    private fun validatedEnrollment(row: Enrollment): Enrollment {
        if (row.activityId != activityId || row.studentId != viewer.id || row.updatedAt < row.createdAt) {
            throw EnrollmentFailure(Reason.INVALID_DATA)
        }
        return row
    }

    private fun show(details: ActivityDetailContent?, enrollment: ActivityEnrollmentUi) {
        completionClock?.cancel()
        val state = if (details == null) ActivityDetailState.RestrictedEnrollment(enrollment)
            else ActivityDetailState.Content(details.copy(enrollment = enrollment))
        _state.value = state
        val activity = details?.activity ?: return
        if (enrollment.canCancel && !enrollment.canComplete && activity.status == ActivityStatus.PUBLISHED) {
            val wait = Duration.between(clock.instant(), activity.endsAt).toMillis().coerceAtLeast(0) + 1
            completionClock = viewModelScope.launch {
                delay(wait)
                if (_state.value == state && activity.completionOpen(clock.instant())) {
                    _state.value = ActivityDetailState.Content(details.copy(enrollment = enrollment.copy(canComplete = true)))
                }
            }
        }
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
            ActivityDetailState.Content(activityDetailContent(activity, school, viewer, manager))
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
    manager: Boolean
): ActivityDetailContent {
    val reservations = activity.knownReservations()
    val seats = reservations?.let { activity.capacity - it }
    return ActivityDetailContent(
        activity = activity,
        schoolName = school,
        organizerName = viewer.displayName.takeIf { viewer.id == activity.authorId && it.isNotBlank() },
        reservations = reservations,
        unreservedSeats = seats,
        canEdit = manager && activity.status != ActivityStatus.REMOVED,
        canManageRoster = manager
    )
}

private fun PromoActivity.enrollmentOpen(now: Instant): Boolean =
    status == ActivityStatus.PUBLISHED && startsAt.isAfter(now)

private fun PromoActivity.completionOpen(now: Instant): Boolean =
    status == ActivityStatus.PUBLISHED && !endsAt.isAfter(now)

private fun ActivityDetailState.canShowOwnedEnrollment() =
    this == ActivityDetailState.NotFound || this == ActivityDetailState.Error(R.string.activity_detail_error_access)

internal fun ActivityDetailState.enrollmentPanel(): ActivityEnrollmentUi? = when (this) {
    is ActivityDetailState.Content -> details.enrollment
    is ActivityDetailState.RestrictedEnrollment -> enrollment
    else -> null
}

internal fun Reason.messageId(): Int = when (this) {
    Reason.UNAVAILABLE -> R.string.activity_enrollment_unavailable
    Reason.ACCESS -> R.string.activity_enrollment_access
    Reason.FULL -> R.string.activity_full
    Reason.CLOSED -> R.string.activity_detail_enrollment_closed
    Reason.NOT_ENDED -> R.string.enrollment_activity_ongoing
    Reason.NETWORK -> R.string.activity_enrollment_network
    Reason.OUTCOME_UNKNOWN, Reason.ALREADY_ENROLLED -> R.string.activity_enrollment_uncertain
    Reason.CONFLICT -> R.string.activity_enrollment_conflict
    Reason.INVALID_DATA -> R.string.activity_enrollment_invalid_data
    else -> R.string.activity_enrollment_failure
}
