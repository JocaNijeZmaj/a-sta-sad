package rs.astasad.app.features.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import rs.astasad.app.R
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.AdminUserFailure
import rs.astasad.app.data.repository.AdminUserFailure.Reason
import rs.astasad.app.data.repository.AdminUserRepository
import rs.astasad.app.data.repository.SchoolRepository

internal data class AdminUsersState(
    val users: List<UserProfile> = emptyList(),
    val schoolNames: Map<String, String> = emptyMap(),
    val search: String = "",
    val role: UserRole? = null,
    val status: AccountStatus? = null,
    val loading: Boolean = true,
    val hasMore: Boolean = false,
    val invalidCount: Int = 0,
    val error: Int? = null
) {
    val matchingUsers get() = users.filter { profile ->
        val term = search.trim()
        (role == null || profile.role == role) && (status == null || profile.status == status) &&
            (profile.displayName.contains(term, ignoreCase = true) || profile.email.contains(term, ignoreCase = true))
    }
}

internal class AdminUsersViewModel(
    private val repository: AdminUserRepository,
    private val schools: SchoolRepository
) : ViewModel() {
    private val _state = MutableStateFlow(AdminUsersState())
    val state = _state.asStateFlow()
    private var cursor: String? = null
    private var request: Job? = null
    private val schoolNames = mutableMapOf<String, String>()

    init { loadMore() }

    fun search(value: String) { _state.update { it.copy(search = value) } }
    fun filterRole(value: UserRole?) { _state.update { it.copy(role = value) } }
    fun filterStatus(value: AccountStatus?) { _state.update { it.copy(status = value) } }

    fun refresh() {
        request?.cancel()
        cursor = null
        _state.update { it.copy(users = emptyList(), invalidCount = 0, hasMore = false) }
        begin()
    }

    fun loadMore() {
        if (request?.isActive != true) begin()
    }

    private fun begin() {
        val after = cursor
        _state.update { it.copy(loading = true, error = null) }
        request = viewModelScope.launch {
            try {
                val page = withTimeoutOrNull(15_000) { repository.listPage(after) }
                    ?: throw AdminUserFailure(Reason.NETWORK)
                val missing = page.users.mapNotNull { it.schoolId }.distinct().filterNot { it in schoolNames }
                val names = coroutineScope {
                    missing.associateWith { id -> async { schoolName(id) } }
                        .mapNotNull { (id, task) -> task.await()?.let { id to it } }
                }
                schoolNames.putAll(names)
                cursor = page.nextUid
                _state.update {
                    it.copy(
                        users = (it.users + page.users).distinctBy(UserProfile::id),
                        schoolNames = schoolNames.toMap(), hasMore = cursor != null,
                        invalidCount = it.invalidCount + page.invalidCount, loading = false
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _state.update { it.copy(loading = false, error = failure.adminUserMessage()) }
            }
        }
    }

    private suspend fun schoolName(id: String): String? = try {
        withTimeoutOrNull(5_000) { schools.getSchool(id)?.name }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

internal fun Exception.adminUserMessage(): Int = when ((this as? AdminUserFailure)?.reason) {
    Reason.CONFIGURATION -> R.string.admin_users_configuration
    Reason.ACCESS -> R.string.admin_users_denied
    Reason.MISSING -> R.string.admin_users_missing
    Reason.INVALID -> R.string.admin_users_invalid
    Reason.MALFORMED -> R.string.admin_users_malformed
    Reason.DUPLICATE -> R.string.admin_users_duplicate
    Reason.STALE -> R.string.admin_users_stale
    Reason.PROGRAM_SCHOOL -> R.string.admin_users_program_school
    Reason.DEACTIVATED -> R.string.admin_users_deactivated
    Reason.PROVISIONING -> R.string.admin_users_provisioning
    Reason.AUTH_DISABLED -> R.string.admin_users_auth_disabled
    Reason.AUTH_DISABLE_PENDING -> R.string.admin_users_disable_pending
    Reason.NETWORK -> R.string.admin_users_network
    else -> R.string.admin_users_error
}
