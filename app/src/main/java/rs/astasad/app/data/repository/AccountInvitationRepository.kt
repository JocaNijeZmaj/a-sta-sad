package rs.astasad.app.data.repository

internal interface AccountInvitationRepository {
    suspend fun register(email: String, password: String)
    suspend fun sendVerification(uid: String)
    suspend fun sendPasswordReset(email: String)
    suspend fun redeem(uid: String, code: String)
}

internal class InvitationFailure(val reason: Reason) : Exception(reason.name) {
    enum class Reason { EXISTING_ACCOUNT, VERIFY_EMAIL, INVALID_CODE, WEAK_PASSWORD, NETWORK, UNAVAILABLE }
}

internal fun validAccountInvitationCode(code: String): Boolean = code.matches(Regex("[0-9a-f]{64}"))
