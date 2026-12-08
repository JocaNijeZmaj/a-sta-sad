package rs.astasad.app.features.activities

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import rs.astasad.app.R
import rs.astasad.app.data.model.School
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.model.canCreateActivity
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.CatalogFailure
import rs.astasad.app.data.repository.SchoolRepository

internal data class ActivityCreateState(
    val canCreate: Boolean = false,
    val canSelectSchool: Boolean = false,
    val form: ActivityCreateForm = ActivityCreateForm(),
    val schoolOptions: List<School> = emptyList(),
    val school: School? = null,
    val loadingSchools: Boolean = false,
    val schoolLoadError: Int? = null,
    val fieldErrors: Map<ActivityCreateField, Int> = emptyMap(),
    val submitting: Boolean = false,
    val submitError: Int? = null,
    val createdActivityId: String? = null
) {
    val busy get() = submitting || createdActivityId != null
}

internal class ActivityCreateViewModel(
    profile: UserProfile?,
    private val activities: ActivityRepository,
    private val schools: SchoolRepository
) : ViewModel() {
    private val assignedSchoolId = profile?.schoolId?.takeIf { profile.role == UserRole.PROFESSOR }
    private val _state = MutableStateFlow(
        ActivityCreateState(canCreate = profile.canCreateActivity(), canSelectSchool = profile?.role == UserRole.ADMIN)
    )
    val state = _state.asStateFlow()

    init {
        loadSchools()
    }

    fun updateForm(field: ActivityCreateField, change: (ActivityCreateForm) -> ActivityCreateForm) {
        _state.update {
            if (!it.canCreate || it.busy) return@update it
            val errors = it.fieldErrors - field
            it.copy(
                form = change(it.form),
                fieldErrors = if (field == ActivityCreateField.START) errors - ActivityCreateField.END else errors
            )
        }
    }

    fun loadSchools() {
        if (!_state.value.canCreate || _state.value.busy || _state.value.loadingSchools) return
        _state.update { it.copy(loadingSchools = true, schoolLoadError = null) }
        viewModelScope.launch {
            try {
                if (assignedSchoolId == null) {
                    val options = schools.listSchools()
                    _state.update { it.copy(schoolOptions = options) }
                } else {
                    val school = schools.getSchool(assignedSchoolId)?.takeIf { it.archivedAt == null }
                    _state.update {
                        if (school != null) it.withSchool(school)
                        else it.copy(school = null, schoolLoadError = R.string.activity_create_assigned_school_missing)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update { it.copy(schoolLoadError = R.string.activity_create_school_load_error) }
            } finally {
                _state.update { it.copy(loadingSchools = false) }
            }
        }
    }

    fun selectSchool(id: String) {
        _state.update { current ->
            if (!current.canCreate || !current.canSelectSchool || current.busy || current.loadingSchools) {
                return@update current
            }
            val school = current.schoolOptions.firstOrNull { it.id == id } ?: return@update current
            current.withSchool(school)
        }
    }

    fun findSchool(input: String) {
        val current = _state.value
        if (!current.canCreate || !current.canSelectSchool || current.busy || current.loadingSchools) return
        val id = input.trim()
        if (id.isEmpty()) {
            showSchoolError(R.string.activity_create_school_id_invalid)
            return
        }
        _state.update {
            it.copy(school = null, loadingSchools = true, fieldErrors = it.fieldErrors - ActivityCreateField.SCHOOL)
        }
        viewModelScope.launch {
            try {
                val school = schools.getSchool(id)?.takeIf { it.archivedAt == null }
                if (school == null) showSchoolError(R.string.activity_create_school_missing)
                else _state.update { it.withSchool(school) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: CatalogFailure) {
                showSchoolError(
                    if (failure.reason == CatalogFailure.Reason.INVALID_INPUT) R.string.activity_create_school_id_invalid
                    else R.string.activity_create_school_load_error
                )
            } catch (_: Exception) {
                showSchoolError(R.string.activity_create_school_load_error)
            } finally {
                _state.update { it.copy(loadingSchools = false) }
            }
        }
    }

    fun submit() {
        val current = _state.value
        if (!current.canCreate || current.busy || current.loadingSchools) return
        val errors = mutableMapOf<ActivityCreateField, Int>()
        val details = current.form.validatedDetails(errors)
        val schoolId = assignedSchoolId ?: current.school?.id
        if (schoolId == null || current.school == null) {
            errors[ActivityCreateField.SCHOOL] = R.string.activity_create_school_required
        }
        _state.update { it.copy(fieldErrors = errors.toMap(), submitError = null) }
        if (details == null || schoolId == null || errors.isNotEmpty()) return

        _state.update { it.copy(submitting = true) }
        viewModelScope.launch {
            try {
                if (schools.getSchool(schoolId)?.takeIf { it.archivedAt == null } == null) {
                    _state.update {
                        it.copy(
                            school = null,
                            schoolOptions = it.schoolOptions.filterNot { school -> school.id == schoolId },
                            schoolLoadError = R.string.activity_create_assigned_school_missing.takeIf {
                                assignedSchoolId != null
                            }
                        )
                    }
                    showSchoolError(R.string.activity_create_school_missing)
                    return@launch
                }
                // For professors this is the displayed assignment. The repository rejects it if the fresh profile differs.
                val activity = activities.createActivity(details, schoolId)
                finishCreation(activity.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ActivityFailure) {
                val id = failure.documentId
                if (failure.reason == ActivityFailure.Reason.CREATED_RESULT_UNAVAILABLE && !id.isNullOrBlank()) {
                    finishCreation(id)
                } else showSubmitError(failure.reason.createMessage())
            } catch (failure: CatalogFailure) {
                showSubmitError(
                    when (failure.reason) {
                        CatalogFailure.Reason.PERMISSION_DENIED, CatalogFailure.Reason.UNAUTHENTICATED ->
                            R.string.activity_create_access_error
                        else -> R.string.activity_create_school_load_error
                    }
                )
            } catch (_: Exception) {
                showSubmitError(R.string.activity_create_error)
            } finally {
                _state.update { it.copy(submitting = false) }
            }
        }
    }

    private fun showSchoolError(message: Int) {
        _state.update { it.copy(fieldErrors = it.fieldErrors + (ActivityCreateField.SCHOOL to message)) }
    }

    private fun showSubmitError(message: Int) {
        _state.update { it.copy(submitError = message) }
    }

    private fun finishCreation(id: String) {
        _state.update { it.copy(createdActivityId = id) }
    }
}

private fun ActivityCreateState.withSchool(value: School): ActivityCreateState =
    copy(school = value, fieldErrors = fieldErrors - ActivityCreateField.SCHOOL)

private fun ActivityFailure.Reason.createMessage(): Int = when (this) {
    ActivityFailure.Reason.PERMISSION_DENIED, ActivityFailure.Reason.UNAUTHENTICATED ->
        R.string.activity_create_access_error
    ActivityFailure.Reason.UNAVAILABLE, ActivityFailure.Reason.CONFIGURATION_UNAVAILABLE ->
        R.string.activity_create_network_error
    ActivityFailure.Reason.INVALID_INPUT -> R.string.activity_create_invalid
    else -> R.string.activity_create_error
}
