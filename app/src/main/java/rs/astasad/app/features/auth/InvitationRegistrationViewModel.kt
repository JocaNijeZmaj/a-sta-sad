package rs.astasad.app.features.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import rs.astasad.app.R
import rs.astasad.app.data.repository.AccountInvitationRepository
import rs.astasad.app.data.repository.InvitationFailure
import rs.astasad.app.data.repository.InvitationFailure.Reason
import rs.astasad.app.data.repository.validAccountInvitationCode

internal data class InvitationRegistrationState(
    val email: String = "",
    val password: String = "",
    val code: String = "",
    val busy: Boolean = false,
    val message: Int? = null,
    val error: Int? = null
)

internal class InvitationRegistrationViewModel(private val repository: AccountInvitationRepository) : ViewModel() {
    private val _state = MutableStateFlow(InvitationRegistrationState())
    val state = _state.asStateFlow()

    fun changeEmail(value: String) = change { it.copy(email = value) }
    fun changePassword(value: String) = change { it.copy(password = value) }
    fun changeCode(value: String) = change { it.copy(code = value) }
    fun clear() { if (!_state.value.busy) _state.value = InvitationRegistrationState() }

    fun signUp() {
        val current = _state.value
        val email = current.email.trim()
        if (!EMAIL.matches(email)) return showError(R.string.auth_error_email)
        if (current.password.length < 6) return showError(R.string.invitation_password)
        if (!validAccountInvitationCode(normalize(current.code))) return showError(R.string.invitation_invalid)
        runAction {
            repository.register(email, current.password)
            _state.update { it.copy(password = "", message = R.string.invitation_verify_instructions) }
        }
    }

    fun sendVerification(uid: String) = runAction {
        repository.sendVerification(uid)
        _state.update { it.copy(message = R.string.invitation_verification_sent) }
    }

    fun resetPassword() {
        val email = _state.value.email.trim()
        if (!EMAIL.matches(email)) return showError(R.string.auth_error_email)
        runAction {
            repository.sendPasswordReset(email)
            _state.update { it.copy(message = R.string.invitation_reset_sent) }
        }
    }

    fun redeem(uid: String) {
        val code = normalize(_state.value.code)
        if (!validAccountInvitationCode(code)) return showError(R.string.invitation_invalid)
        runAction {
            repository.redeem(uid, code)
            _state.update { it.copy(code = "", password = "") }
        }
    }

    private fun change(edit: (InvitationRegistrationState) -> InvitationRegistrationState) {
        _state.update { if (it.busy) it else edit(it).copy(error = null, message = null) }
    }

    private fun showError(id: Int) = _state.update { it.copy(error = id) }

    private fun runAction(block: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null, message = null) }
        viewModelScope.launch {
            try {
                withTimeoutOrNull(25_000) { block(); true } ?: throw InvitationFailure(Reason.NETWORK)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                showError(when ((failure as? InvitationFailure)?.reason) {
                    Reason.EXISTING_ACCOUNT -> R.string.invitation_existing_account
                    Reason.VERIFY_EMAIL -> R.string.invitation_verify_instructions
                    Reason.INVALID_CODE -> R.string.invitation_invalid
                    Reason.WEAK_PASSWORD -> R.string.invitation_password
                    Reason.NETWORK -> R.string.invitation_network
                    else -> R.string.invitation_unavailable
                })
            } finally {
                _state.update { it.copy(busy = false, password = "") }
            }
        }
    }

    private companion object {
        val EMAIL = Regex("""[^\s@]+@[^\s@]+\.[^\s@]+""")
        fun normalize(code: String) = code.trim().lowercase(Locale.ROOT)
    }
}
