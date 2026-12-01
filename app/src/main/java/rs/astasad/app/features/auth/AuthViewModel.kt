package rs.astasad.app.features.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import rs.astasad.app.R
import rs.astasad.app.data.repository.AuthRepository

internal class AuthViewModel(private val repository: AuthRepository) : ViewModel() {
    private val _session = MutableStateFlow<AuthSession>(AuthSession.Checking)
    val session = _session.asStateFlow()

    private val _loginForm = MutableStateFlow(LoginFormState())
    val loginForm = _loginForm.asStateFlow()

    private val _logout = MutableStateFlow(LogoutState())
    val logout = _logout.asStateFlow()

    private var sessionObserver: Job? = null

    init {
        observeSession()
    }

    fun retrySession() {
        if (_session.value is AuthSession.Unavailable) observeSession()
    }

    fun updateEmail(email: String) {
        if (!canEditForm()) return
        _loginForm.update { it.copy(email = email, emailError = null, problem = null) }
    }

    fun updatePassword(password: String) {
        if (!canEditForm()) return
        _loginForm.update { it.copy(password = password, passwordError = null, problem = null) }
    }

    fun signIn() {
        if (!canEditForm()) return
        val form = _loginForm.value
        val email = form.email.trim()
        val emailError = when {
            email.isEmpty() -> R.string.auth_email_required
            !emailPattern.matches(email) -> R.string.auth_error_email
            else -> null
        }
        val passwordError = if (form.password.isEmpty()) R.string.auth_password_required else null
        if (emailError != null || passwordError != null) {
            _loginForm.value = form.copy(emailError = emailError, passwordError = passwordError, problem = null)
            return
        }

        _loginForm.value = form.copy(emailError = null, passwordError = null, problem = null, isSubmitting = true)
        viewModelScope.launch {
            try {
                val problem = runOperation {
                    repository.signIn(email, form.password)
                    session.first { it != AuthSession.SignedOut }
                }
                if (_session.value == AuthSession.SignedOut) _loginForm.update { it.copy(problem = problem) }
            } finally {
                _loginForm.update { it.copy(isSubmitting = false) }
            }
        }
    }

    fun signOut() {
        if (_session.value !is AuthSession.SignedIn || _logout.value.isSubmitting) return
        _loginForm.update { it.copy(password = "") }
        _logout.value = LogoutState(isSubmitting = true)
        viewModelScope.launch {
            try {
                val problem = runOperation {
                    repository.signOut()
                    session.first { it !is AuthSession.SignedIn }
                }
                if (_session.value is AuthSession.SignedIn) _logout.update { it.copy(problem = problem) }
            } finally {
                _logout.update { it.copy(isSubmitting = false) }
            }
        }
    }

    private fun canEditForm(): Boolean =
        _session.value == AuthSession.SignedOut && !_loginForm.value.isSubmitting

    private fun observeSession() {
        sessionObserver?.cancel()
        _session.value = AuthSession.Checking
        sessionObserver = viewModelScope.launch {
            val initialCheck = launch {
                delay(SESSION_CHECK_TIMEOUT_MS)
                if (_session.value == AuthSession.Checking) {
                    setSession(AuthSession.Unavailable(AuthProblem.TIMED_OUT))
                }
            }
            try {
                repository.observeSession().collect { userId ->
                    initialCheck.cancel()
                    setSession(if (userId == null) AuthSession.SignedOut else AuthSession.SignedIn(userId))
                }
                setSession(AuthSession.Unavailable(AuthProblem.UNEXPECTED))
            } catch (failure: CancellationException) {
                if (currentCoroutineContext().isActive) {
                    setSession(AuthSession.Unavailable(AuthProblem.UNEXPECTED))
                }
                throw failure
            } catch (failure: Exception) {
                setSession(AuthSession.Unavailable(AuthProblem.from(failure)))
            } finally {
                initialCheck.cancel()
            }
        }
    }

    private fun setSession(next: AuthSession) {
        if (_session.value == next) return
        _loginForm.update { LoginFormState(isSubmitting = it.isSubmitting) }
        _logout.update { LogoutState(isSubmitting = it.isSubmitting) }
        _session.value = next
    }

    private suspend fun runOperation(operation: suspend () -> Unit): AuthProblem? =
        try {
            val completed = withTimeoutOrNull(AUTH_OPERATION_TIMEOUT_MS) {
                operation()
                true
            }
            if (completed == true) null else AuthProblem.TIMED_OUT
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            AuthProblem.from(failure)
        }

    companion object {
        internal const val SESSION_CHECK_TIMEOUT_MS = 10_000L
        internal const val AUTH_OPERATION_TIMEOUT_MS = 20_000L
        private val emailPattern = Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")
    }
}
