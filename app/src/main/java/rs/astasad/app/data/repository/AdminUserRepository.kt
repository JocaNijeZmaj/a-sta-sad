package rs.astasad.app.data.repository

import java.time.Instant
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole

internal interface AdminUserRepository {
    val usesInvitations: Boolean get() = false
    suspend fun invite(email: String, displayName: String, role: UserRole, schoolId: String?): AdminInvitation =
        throw AdminUserFailure(AdminUserFailure.Reason.CONFIGURATION)

    suspend fun listPage(afterUid: String?): AdminUserPage
    suspend fun getUser(uid: String): ManagedUser?
    suspend fun create(email: String, displayName: String, role: UserRole, schoolId: String?): String
    suspend fun update(user: ManagedUser, edit: ManagedUserEdit)
    suspend fun changeStatus(user: ManagedUser, action: AdminUserAction)
    suspend fun sendOnboarding(user: ManagedUser)
}

internal data class AdminInvitation(val code: String, val expiresAt: Instant)

internal data class AdminUserPage(
    val users: List<UserProfile>,
    val nextUid: String?,
    val invalidCount: Int = 0
)

internal data class ManagedUser(
    val profile: UserProfile,
    val revision: Instant,
    val deactivated: Boolean,
    val provisioning: Boolean,
    val authEnabled: Boolean?
)

internal data class ManagedUserEdit(
    val displayName: String,
    val phone: String?,
    val role: UserRole,
    val schoolId: String?
)

internal enum class AdminUserAction { BAN, REACTIVATE, DEACTIVATE }

internal class AdminUserFailure(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        CONFIGURATION, ACCESS, MISSING, INVALID, MALFORMED, DUPLICATE, STALE,
        PROGRAM_SCHOOL, DEACTIVATED, PROVISIONING, AUTH_DISABLED, AUTH_DISABLE_PENDING,
        NETWORK, UNEXPECTED
    }
}
