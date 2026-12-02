package rs.astasad.app.features.activities

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.canCreateActivity
import rs.astasad.app.data.model.canManageActivity
import rs.astasad.app.data.model.knownReservations
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.ActivityFailure.Reason
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.SchoolRepository

internal enum class ActivityEditResult { SAVED, CANCELLED, REMOVED }

internal data class ActivityEditState(
    val activity: PromoActivity? = null,
    val schoolName: String? = null,
    val form: ActivityCreateForm = ActivityCreateForm(),
    val errors: Map<ActivityCreateField, Int> = emptyMap(),
    val loading: Boolean = true,
    val submitting: Boolean = false,
    val error: Int? = null,
    val needsReload: Boolean = false,
    val result: ActivityEditResult? = null
) {
    val busy get() = submitting || result != null
    val canChange get() = activity != null && !loading && !busy && !needsReload
    val hasChanges get() = activity?.toActivityForm() != form
}

internal class ActivityEditViewModel(
    private val id: String,
    private val viewer: UserProfile,
    private val activities: ActivityRepository,
    private val schools: SchoolRepository
) : ViewModel() {
    private val _state = MutableStateFlow(ActivityEditState(loading = false))
    val state = _state.asStateFlow()

    init { reload() }

    fun reload() {
        if (_state.value.loading || _state.value.busy) return
        _state.value = ActivityEditState()
        viewModelScope.launch {
            try {
                if (!viewer.canCreateActivity()) throw ActivityFailure(Reason.PERMISSION_DENIED)
                val activity = withTimeout(15_000) { activities.getActivity(id) }
                    ?: throw ActivityFailure(Reason.NOT_FOUND)
                if (activity.id != id || !viewer.canManageActivity(activity)) throw ActivityFailure(Reason.PERMISSION_DENIED)
                if (activity.status == ActivityStatus.REMOVED) throw ActivityFailure(Reason.INVALID_STATUS_TRANSITION)
                val school = schools.activitySchoolName(activity.schoolId)
                _state.value = ActivityEditState(
                    activity = activity, schoolName = school, form = activity.toActivityForm(), loading = false
                )
            } catch (_: TimeoutCancellationException) {
                _state.value = ActivityEditState(loading = false, error = R.string.activities_error_network)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ActivityFailure) {
                _state.value = ActivityEditState(loading = false, error = failure.reason.activityEditError())
            } catch (_: Exception) {
                _state.value = ActivityEditState(loading = false, error = R.string.activity_edit_error)
            }
        }
    }

    fun updateForm(field: ActivityCreateField, change: (ActivityCreateForm) -> ActivityCreateForm) {
        _state.update {
            if (!it.canChange) return@update it
            val errors = it.errors - field
            it.copy(
                form = change(it.form),
                errors = if (field == ActivityCreateField.START) errors - ActivityCreateField.END else errors
            )
        }
    }

    fun save() {
        val current = _state.value
        val activity = current.activity ?: return
        if (!current.canChange || !current.hasChanges) return
        val errors = mutableMapOf<ActivityCreateField, Int>()
        val details = current.form.validatedDetails(errors, activity)
        val reserved = activity.knownReservations()
        if (details != null && reserved != null && details.capacity < reserved) {
            errors[ActivityCreateField.CAPACITY] = R.string.activity_edit_capacity_reserved
        }
        _state.update { it.copy(errors = errors.toMap(), error = null) }
        if (details == null || errors.isNotEmpty()) return

        mutate(ActivityEditResult.SAVED) {
            activities.updateActivity(id, details, activity.updatedAt)
        }
    }

    fun cancelActivity() {
        val current = _state.value
        val activity = current.activity ?: return
        if (!current.canChange || activity.status != ActivityStatus.PUBLISHED) return
        mutate(ActivityEditResult.CANCELLED) { activities.cancelActivity(id, activity.updatedAt) }
    }

    fun removeActivity() {
        val current = _state.value
        val activity = current.activity ?: return
        if (!current.canChange) return
        mutate(ActivityEditResult.REMOVED) { activities.removeActivity(id, activity.updatedAt) }
    }

    private fun mutate(result: ActivityEditResult, write: suspend () -> Unit) {
        _state.update { it.copy(submitting = true, error = null) }
        viewModelScope.launch {
            try {
                write()
                _state.update { it.copy(result = result) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ActivityFailure) {
                _state.update {
                    it.copy(
                        error = failure.reason.activityEditError(),
                        needsReload = failure.reason in setOf(
                            Reason.STALE_ACTIVITY, Reason.INVALID_STATUS_TRANSITION, Reason.NOT_FOUND
                        )
                    )
                }
            } catch (_: Exception) {
                _state.update { it.copy(error = R.string.activity_edit_error) }
            } finally {
                _state.update { it.copy(submitting = false) }
            }
        }
    }
}

private fun Reason.activityEditError(): Int = when (this) {
    Reason.PERMISSION_DENIED, Reason.UNAUTHENTICATED -> R.string.activity_edit_access
    Reason.CONFIGURATION_UNAVAILABLE -> R.string.activities_error_configuration
    Reason.UNAVAILABLE -> R.string.activities_error_network
    Reason.NOT_FOUND -> R.string.activity_detail_missing
    Reason.MALFORMED_DOCUMENT -> R.string.activity_detail_error_data
    Reason.INVALID_INPUT -> R.string.activity_create_invalid
    Reason.INVALID_STATUS_TRANSITION -> R.string.activity_edit_status_error
    Reason.CAPACITY_BELOW_RESERVATIONS -> R.string.activity_edit_capacity_reserved
    Reason.STALE_ACTIVITY -> R.string.activity_edit_stale
    else -> R.string.activity_edit_error
}
