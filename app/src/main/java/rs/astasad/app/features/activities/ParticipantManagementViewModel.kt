package rs.astasad.app.features.activities

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.EnrollmentStatus
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.canManageActivity
import rs.astasad.app.data.model.canCreateActivity
import rs.astasad.app.data.model.knownReservations
import rs.astasad.app.data.repository.ActivityDetails
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.EnrollmentCursor
import rs.astasad.app.data.repository.EnrollmentFailure
import rs.astasad.app.data.repository.EnrollmentFailure.Reason
import rs.astasad.app.data.repository.EnrollmentRepository
import rs.astasad.app.data.repository.ParticipantIdentity
import rs.astasad.app.data.repository.RosterParticipant

internal data class ParticipantManagementState(
    val activity: PromoActivity? = null,
    val rows: List<RosterParticipant> = emptyList(),
    val next: EnrollmentCursor? = null,
    val loading: Boolean = false,
    val busy: Boolean = false,
    val blocked: Boolean = false,
    val canAdd: Boolean = false,
    val email: String = "",
    val candidate: ParticipantIdentity? = null,
    val errorId: Int? = null,
    val noticeId: Int? = null
) {
    val waiting get() = loading || busy
    val canWrite get() = activity != null && !waiting && !blocked
}

internal class ParticipantManagementViewModel(
    private val id: String,
    private val viewer: UserProfile,
    private val activities: ActivityRepository,
    private val enrollments: EnrollmentRepository,
    private val clock: Clock = Clock.systemUTC()
) : ViewModel() {
    private val _state = MutableStateFlow(ParticipantManagementState())
    val state = _state.asStateFlow()

    init { refresh() }

    fun refresh() = load(null)
    fun loadMore() { _state.value.next?.let(::load) }

    fun changeEmail(email: String) {
        _state.update { if (it.waiting) it else it.copy(email = email, candidate = null) }
    }

    fun lookup() {
        val current = _state.value
        val activity = current.activity ?: return
        if (!current.canWrite || !activity.openForRosterAdd()) return
        val email = current.email.trim()
        if (email.length > 254 || !EMAIL.matches(email)) {
            _state.update { it.copy(errorId = R.string.roster_invalid_email, candidate = null) }
            return
        }
        _state.update { it.copy(busy = true, candidate = null, errorId = null, noticeId = null) }
        viewModelScope.launch {
            try {
                val candidate = withTimeout(22_000) { enrollments.lookupParticipant(id, email) }
                _state.update {
                    it.copy(
                        candidate = candidate,
                        errorId = R.string.roster_candidate_missing.takeIf { candidate == null }
                    )
                }
            } catch (_: TimeoutCancellationException) {
                _state.update { it.copy(errorId = R.string.activity_enrollment_network) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: EnrollmentFailure) {
                if (failure.reason == Reason.ACCESS) discardRoster()
                else _state.update { it.copy(errorId = failure.reason.rosterMessage()) }
            } catch (_: Exception) {
                _state.update { it.copy(errorId = R.string.activity_enrollment_failure) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun add() {
        val current = _state.value
        val candidate = current.candidate ?: return
        if (!current.canWrite || current.activity?.openForRosterAdd() != true) return
        mutate(
            success = R.string.roster_added,
            reached = { confirmParticipant(candidate.studentId, EnrollmentStatus.ACTIVE) }
        ) { enrollments.addParticipant(id, candidate.studentId) }
    }

    fun remove(row: RosterParticipant) {
        val current = _state.value
        val enrollment = row.enrollment
        if (!current.canWrite || row !in current.rows || enrollment.status != EnrollmentStatus.ACTIVE) return
        mutate(
            success = R.string.roster_removed,
            reached = { confirmParticipant(enrollment.studentId, EnrollmentStatus.CANCELLED) }
        ) { enrollments.removeParticipant(id, enrollment.studentId, enrollment.updatedAt) }
    }

    fun updateCapacity(input: String) {
        val current = _state.value
        val activity = current.activity ?: return
        if (!current.canWrite || activity.status == ActivityStatus.REMOVED) return
        val capacity = input.trim().toIntOrNull()
        val reserved = activity.knownReservations()
        val error = when {
            capacity == null || capacity <= 0 -> R.string.activity_create_capacity_invalid
            reserved == null -> R.string.activity_enrollment_capacity_refresh
            capacity < reserved -> R.string.activity_edit_capacity_reserved
            else -> null
        }
        if (error != null || capacity == null) {
            _state.update { it.copy(errorId = error) }
            return
        }
        // Keep the existing optimistic revision and FB-12 transaction for edits to the activity document.
        mutate(success = R.string.roster_capacity_saved, reached = { it.capacity == capacity }) {
            activities.updateActivity(
                id,
                ActivityDetails(
                    activity.title, activity.description, activity.type, activity.startsAt, activity.endsAt,
                    activity.location, capacity, activity.costMinorUnits
                ),
                activity.updatedAt
            )
        }
    }

    private fun load(after: EnrollmentCursor?) {
        if (_state.value.waiting) return
        _state.update { it.copy(loading = true, errorId = null, candidate = null) }
        viewModelScope.launch {
            try {
                snapshot(after)
            } catch (cancelled: CancellationException) {
                if (cancelled !is TimeoutCancellationException) throw cancelled
                applyReadFailure(R.string.activity_enrollment_network)
            } catch (failure: Exception) {
                applyReadFailure(failure.rosterError())
            } finally {
                _state.update { it.copy(loading = false) }
            }
        }
    }

    private fun mutate(success: Int, reached: suspend (PromoActivity) -> Boolean, write: suspend () -> Unit) {
        _state.update { it.copy(busy = true, errorId = null, noticeId = null, candidate = null) }
        viewModelScope.launch {
            try {
                val failure = try {
                    withTimeout(25_000) { write() }
                    null
                } catch (cancelled: CancellationException) {
                    if (cancelled !is TimeoutCancellationException) throw cancelled
                    R.string.roster_uncertain
                } catch (error: Exception) {
                    error.rosterError(mutating = true)
                }
                if (failure == R.string.roster_access) {
                    discardRoster()
                    return@launch
                }
                val activity = snapshot(null)
                val confirmed = failure == null || (failure == R.string.roster_uncertain && reached(activity))
                _state.update {
                    it.copy(
                        errorId = failure.takeUnless { confirmed },
                        noticeId = success.takeIf { confirmed },
                        blocked = !confirmed && failure == R.string.roster_uncertain
                    )
                }
            } catch (cancelled: CancellationException) {
                if (cancelled !is TimeoutCancellationException) throw cancelled
                applyReadFailure(R.string.roster_uncertain)
            } catch (failure: Exception) {
                val message = failure.rosterError()
                applyReadFailure(if (message == R.string.roster_access) message else R.string.roster_uncertain)
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    private suspend fun snapshot(after: EnrollmentCursor?): PromoActivity {
        if (!viewer.canCreateActivity()) throw EnrollmentFailure(Reason.ACCESS)
        if (!enrollments.isAvailable) throw EnrollmentFailure(Reason.UNAVAILABLE)
        val activity = withTimeout(15_000) { activities.getActivity(id) } ?: throw EnrollmentFailure(Reason.MISSING)
        if (activity.id != id || !viewer.canManageActivity(activity)) throw EnrollmentFailure(Reason.ACCESS)
        val page = withTimeout(22_000) { enrollments.listParticipantPage(id, after) }
        if (page.items.any { it.enrollment.activityId != id }) throw EnrollmentFailure(Reason.INVALID_DATA)
        _state.update {
            val previous = if (after == null) emptyList() else it.rows
            it.copy(
                activity = activity, rows = (previous + page.items).distinctBy { row -> row.enrollment.id },
                next = page.next, blocked = false, canAdd = activity.openForRosterAdd()
            )
        }
        return activity
    }

    private suspend fun confirmParticipant(studentId: String, status: EnrollmentStatus): Boolean =
        withTimeout(22_000) { enrollments.getParticipant(id, studentId)?.enrollment?.status == status }

    private fun PromoActivity.openForRosterAdd() =
        status == ActivityStatus.PUBLISHED && startsAt.isAfter(clock.instant()) &&
            (knownReservations()?.let { it < capacity } == true)

    private fun applyReadFailure(message: Int) {
        if (message == R.string.roster_access) discardRoster()
        else _state.update { it.copy(errorId = message, blocked = true) }
    }

    private fun discardRoster() {
        _state.value = ParticipantManagementState(errorId = R.string.roster_access, blocked = true)
    }

    private companion object {
        val EMAIL = Regex("""[^\s@]+@[^\s@]+\.[^\s@]+""")
    }
}

private fun Exception.rosterError(mutating: Boolean = false): Int = when (this) {
    is EnrollmentFailure -> reason.rosterMessage()
    is ActivityFailure -> when (reason) {
        ActivityFailure.Reason.PERMISSION_DENIED, ActivityFailure.Reason.UNAUTHENTICATED -> R.string.roster_access
        ActivityFailure.Reason.NOT_FOUND -> R.string.activity_detail_missing
        ActivityFailure.Reason.CAPACITY_BELOW_RESERVATIONS -> R.string.activity_edit_capacity_reserved
        ActivityFailure.Reason.STALE_ACTIVITY -> R.string.activity_edit_stale
        ActivityFailure.Reason.UNAVAILABLE -> if (mutating) R.string.roster_uncertain else R.string.activity_enrollment_network
        else -> R.string.activity_edit_error
    }
    else -> if (mutating) R.string.roster_uncertain else R.string.activity_enrollment_failure
}

private fun Reason.rosterMessage(): Int = when (this) {
    Reason.ACCESS -> R.string.roster_access
    Reason.UNAVAILABLE -> R.string.roster_unavailable
    Reason.ALREADY_ENROLLED -> R.string.roster_already_enrolled
    Reason.INELIGIBLE_PARTICIPANT -> R.string.roster_candidate_missing
    Reason.OUTCOME_UNKNOWN -> R.string.roster_uncertain
    Reason.MISSING -> R.string.roster_missing
    Reason.INVALID_INPUT -> R.string.roster_invalid_input
    else -> messageId()
}
