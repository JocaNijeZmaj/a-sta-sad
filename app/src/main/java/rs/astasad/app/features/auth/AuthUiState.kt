package rs.astasad.app.features.auth

import rs.astasad.app.R
import rs.astasad.app.data.repository.AuthFailure

internal sealed interface AuthSession {
    data object Checking : AuthSession
    data object SignedOut : AuthSession
    data class SignedIn(val userId: String) : AuthSession
    data class Unavailable(val problem: AuthProblem) : AuthSession
}

internal data class LoginFormState(
    val email: String = "",
    val password: String = "",
    val emailError: Int? = null,
    val passwordError: Int? = null,
    val problem: AuthProblem? = null,
    val isSubmitting: Boolean = false
)

internal data class LogoutState(
    val problem: AuthProblem? = null,
    val isSubmitting: Boolean = false
)

internal enum class AuthProblem(val messageId: Int) {
    INVALID_CREDENTIALS(R.string.auth_error_credentials),
    INVALID_EMAIL(R.string.auth_error_email),
    NETWORK(R.string.auth_error_network),
    RATE_LIMITED(R.string.auth_error_rate_limit),
    CONFIGURATION_UNAVAILABLE(R.string.auth_error_configuration),
    TIMED_OUT(R.string.auth_error_timeout),
    UNEXPECTED(R.string.auth_error_unexpected);

    companion object {
        fun from(failure: Exception): AuthProblem = when ((failure as? AuthFailure)?.reason) {
            AuthFailure.Reason.INVALID_CREDENTIALS -> INVALID_CREDENTIALS
            AuthFailure.Reason.INVALID_EMAIL -> INVALID_EMAIL
            AuthFailure.Reason.NETWORK -> NETWORK
            AuthFailure.Reason.RATE_LIMITED -> RATE_LIMITED
            AuthFailure.Reason.CONFIGURATION_UNAVAILABLE -> CONFIGURATION_UNAVAILABLE
            else -> UNEXPECTED
        }
    }
}
