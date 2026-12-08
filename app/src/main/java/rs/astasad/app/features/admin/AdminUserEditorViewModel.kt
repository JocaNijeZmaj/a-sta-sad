package rs.astasad.app.features.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import rs.astasad.app.R
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.School
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.AdminInvitation
import rs.astasad.app.data.repository.AdminUserAction
import rs.astasad.app.data.repository.AdminUserFailure
import rs.astasad.app.data.repository.AdminUserFailure.Reason
import rs.astasad.app.data.repository.AdminUserRepository
import rs.astasad.app.data.repository.ManagedUser
import rs.astasad.app.data.repository.ManagedUserEdit
import rs.astasad.app.data.repository.SchoolRepository

internal enum class AdminUserField { NAME, EMAIL, ROLE, SCHOOL, PHONE }

internal data class AdminUserForm(
    val name: String = "",
    val email: String = "",
    val role: UserRole? = null,
    val schoolId: String = "",
    val phone: String = ""
)

internal data class AdminUserEditorState(
    val creating: Boolean,
    val user: ManagedUser? = null,
    val self: Boolean = false,
    val form: AdminUserForm = AdminUserForm(),
    val schools: List<School> = emptyList(),
    val fields: Map<AdminUserField, Int> = emptyMap(),
    val loading: Boolean = false,
    val busy: Boolean = false,
    val stale: Boolean = false,
    val error: Int? = null,
    val notice: Int? = null,
    val createdUid: String? = null,
    val revisionCount: Int = 0,
    val usesInvitations: Boolean = false,
    val invitation: AdminInvitation? = null
) {
    val canEdit get() = !busy && !loading && !stale && !self &&
        (creating && createdUid == null && invitation == null || user?.let { !it.deactivated && !it.provisioning } == true)
}

internal class AdminUserEditorViewModel(
    initialUid: String?,
    private val adminUid: String,
    private val repository: AdminUserRepository,
    private val schools: SchoolRepository,
    created: Boolean = false
) : ViewModel() {
    private val uid = initialUid
    private val _state = MutableStateFlow(
        AdminUserEditorState(initialUid == null, self = initialUid == adminUid, loading = initialUid != null,
            notice = R.string.admin_users_created.takeIf { created }, usesInvitations = repository.usesInvitations)
    )
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            if (uid != null) readUser(uid)
        }
        viewModelScope.launch {
            try {
                val page = withTimeoutOrNull(7_000) { schools.listSchools() }.orEmpty()
                _state.update { it.copy(schools = page) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The school ID field still allows selecting a valid school via server validation.
            }
        }
    }

    fun reload() {
        val id = uid ?: return
        if (_state.value.busy || _state.value.loading) return
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch { readUser(id) }
    }

    fun change(field: AdminUserField, update: (AdminUserForm) -> AdminUserForm) {
        _state.update { if (it.canEdit) it.copy(form = update(it.form), fields = it.fields - field) else it }
    }

    fun save() {
        val state = _state.value
        if (!state.canEdit) return
        val form = state.form
        val name = form.name.trim()
        val email = form.email.trim()
        val schoolId = form.schoolId.trim().ifEmpty { null }
        val phone = form.phone.trim().ifEmpty { null }
        val role = form.role
        val errors = buildMap {
            if (name.isEmpty() || name.length > 100) put(AdminUserField.NAME, R.string.admin_users_name_invalid)
            if (state.creating && (email.length > 254 || !EMAIL.matches(email))) put(AdminUserField.EMAIL, R.string.admin_users_email_invalid)
            if (role == null) put(AdminUserField.ROLE, R.string.admin_users_role_required)
            if (role == UserRole.PROFESSOR && schoolId == null) put(AdminUserField.SCHOOL, R.string.admin_users_school_required)
            if (schoolId?.contains('/') == true) put(AdminUserField.SCHOOL, R.string.admin_users_school_invalid)
            if (phone != null && phone.length > 40) put(AdminUserField.PHONE, R.string.admin_users_phone_invalid)
        }
        _state.update { it.copy(fields = errors, error = null) }
        if (errors.isNotEmpty() || role == null) return
        if (state.creating) {
            runAction {
                if (repository.usesInvitations) {
                    val invitation = repository.invite(email, name, role, schoolId)
                    _state.update { it.copy(invitation = invitation) }
                } else {
                    val created = repository.create(email, name, role, schoolId)
                    _state.update { it.copy(createdUid = created) }
                }
            }
        } else {
            val user = state.user ?: return
            runAction {
                repository.update(user, ManagedUserEdit(name, phone, role, schoolId))
                confirmed(user.profile.id, R.string.admin_users_saved)
            }
        }
    }

    fun status(action: AdminUserAction) {
        val state = _state.value
        val user = state.user ?: return
        if (state.self || state.loading || state.busy || state.stale || user.provisioning) return
        val allowed = when (action) {
            AdminUserAction.BAN -> !user.deactivated && user.profile.status == AccountStatus.ACTIVE
            AdminUserAction.REACTIVATE -> !user.deactivated && user.profile.status == AccountStatus.BANNED && user.authEnabled != false
            AdminUserAction.DEACTIVATE -> !user.deactivated || (!state.usesInvitations && user.authEnabled == true)
        }
        if (!allowed) return
        runAction {
            repository.changeStatus(user, action)
            confirmed(user.profile.id, when (action) {
                AdminUserAction.BAN -> R.string.admin_users_banned_success
                AdminUserAction.REACTIVATE -> R.string.admin_users_reactivated
                AdminUserAction.DEACTIVATE -> if (repository.usesInvitations) R.string.invitation_app_deactivated else R.string.admin_users_removed
            })
        }
    }

    fun sendOnboarding() {
        val state = _state.value
        val user = state.user ?: return
        if (!state.canEdit || user.authEnabled == false || user.profile.status != AccountStatus.ACTIVE) return
        runAction {
            repository.sendOnboarding(user)
            _state.update { it.copy(notice = R.string.admin_users_invite_sent) }
        }
    }

    private fun runAction(action: suspend () -> Unit) {
        _state.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val reason = (failure as? AdminUserFailure)?.reason
                if (reason == Reason.AUTH_DISABLE_PENDING && uid != null) {
                    _state.update { it.copy(revisionCount = it.revisionCount + 1) }
                    readUser(uid)
                }
                _state.update {
                    it.copy(
                        error = failure.adminUserMessage(),
                        stale = it.stale || reason == Reason.STALE || (reason == Reason.AUTH_DISABLE_PENDING && it.user?.deactivated != true)
                    )
                }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    private suspend fun confirmed(id: String, message: Int) {
        _state.update { it.copy(notice = message, revisionCount = it.revisionCount + 1) }
        readUser(id)
    }

    private suspend fun readUser(id: String) {
        try {
            val user = withTimeoutOrNull(23_000) {
                repository.getUser(id) ?: throw AdminUserFailure(Reason.MISSING)
            } ?: throw AdminUserFailure(Reason.NETWORK)
            val profile = user.profile
            _state.update {
                it.copy(
                    user = user, loading = false, stale = false, fields = emptyMap(), error = null,
                    form = AdminUserForm(profile.displayName, profile.email, profile.role, profile.schoolId.orEmpty(), profile.phone.orEmpty())
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            _state.update { it.copy(user = null, loading = false, error = failure.adminUserMessage()) }
        }
    }

    private companion object {
        val EMAIL = Regex("""[^\s@]+@[^\s@]+\.[^\s@]+""")
    }
}
