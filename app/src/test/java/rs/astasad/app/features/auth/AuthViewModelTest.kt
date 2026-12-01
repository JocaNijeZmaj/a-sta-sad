package rs.astasad.app.features.auth

import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import rs.astasad.app.R
import rs.astasad.app.data.repository.AuthFailure
import rs.astasad.app.data.repository.AuthRepository

@OptIn(ExperimentalCoroutinesApi::class)
class AuthViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val repository = FakeAuthRepository()
    private val email = "${UUID.randomUUID()}@example.invalid"
    private val password = " ${UUID.randomUUID()} "
    private lateinit var viewModel: AuthViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun restoresAnExistingSessionWithoutSubmittingCredentials() = runTest {
        repository.emitSession("restored-uid")
        val auth = createViewModel()
        assertEquals(AuthSession.Checking, auth.session.value)

        runCurrent()

        assertEquals(AuthSession.SignedIn("restored-uid"), auth.session.value)
        assertEquals(0, repository.signInCalls)
        assertEquals(LoginFormState(), auth.loginForm.value)
    }

    @Test
    fun validatesEmptyAndMalformedCredentialsBeforeCallingRepository() = runTest {
        val auth = createSignedOutViewModel()
        runCurrent()

        auth.signIn()
        assertEquals(R.string.auth_email_required, auth.loginForm.value.emailError)
        assertEquals(R.string.auth_password_required, auth.loginForm.value.passwordError)
        auth.updateEmail("invalid-address")
        auth.updatePassword(password)
        auth.signIn()

        assertEquals(R.string.auth_error_email, auth.loginForm.value.emailError)
        assertNull(auth.loginForm.value.passwordError)
        assertEquals(0, repository.signInCalls)
        assertFalse(auth.loginForm.value.isSubmitting)
    }

    @Test
    fun submissionStaysPendingUntilSessionConfirmationAndClearsPasswordOnSuccess() = runTest {
        val auth = createSignedOutViewModel()
        runCurrent()
        val request = CompletableDeferred<Unit>()
        repository.signInAction = { request.await() }
        enterCredentials(auth)

        auth.signIn()
        auth.signIn()
        runCurrent()
        assertTrue(auth.loginForm.value.isSubmitting)
        assertEquals(1, repository.signInCalls)
        assertEquals(email to password, repository.credentials)
        request.complete(Unit)
        runCurrent()
        assertEquals(AuthSession.SignedOut, auth.session.value)
        assertTrue(auth.loginForm.value.isSubmitting)

        repository.emitSession("signed-in-uid")
        runCurrent()
        assertEquals(AuthSession.SignedIn("signed-in-uid"), auth.session.value)
        assertEquals("", auth.loginForm.value.password)
        assertFalse(auth.loginForm.value.isSubmitting)
        assertNull(auth.loginForm.value.problem)
    }

    @Test
    fun wrongCredentialsAndNetworkErrorsLeaveUserSignedOutAndAllowRetry() = runTest {
        val auth = createSignedOutViewModel()
        runCurrent()
        enterCredentials(auth)
        val failures = listOf(
            AuthFailure.Reason.INVALID_CREDENTIALS to AuthProblem.INVALID_CREDENTIALS,
            AuthFailure.Reason.NETWORK to AuthProblem.NETWORK
        )
        for ((reason, expected) in failures) {
            repository.signInAction = { throw AuthFailure(reason) }
            auth.signIn()
            runCurrent()
            assertEquals(expected, auth.loginForm.value.problem)
            assertFalse(auth.loginForm.value.isSubmitting)
            assertEquals(AuthSession.SignedOut, auth.session.value)
        }
        assertEquals(2, repository.signInCalls)
    }

    @Test
    fun missingConfigEndsStartupLoadingAndSessionCheckCanBeRetried() = runTest {
        repository.observationFailure = AuthFailure(AuthFailure.Reason.CONFIGURATION_UNAVAILABLE)
        val auth = createViewModel()
        runCurrent()
        assertEquals(AuthSession.Unavailable(AuthProblem.CONFIGURATION_UNAVAILABLE), auth.session.value)
        auth.signIn()
        assertEquals(0, repository.signInCalls)

        repository.observationFailure = null
        repository.emitSession(null)
        auth.retrySession()
        runCurrent()
        assertEquals(AuthSession.SignedOut, auth.session.value)
    }

    @Test
    fun startupTimesOutAndLateSessionRestorationStillWorks() = runTest {
        val auth = createViewModel()
        runCurrent()
        advanceTimeBy(AuthViewModel.SESSION_CHECK_TIMEOUT_MS)
        runCurrent()
        assertEquals(AuthSession.Unavailable(AuthProblem.TIMED_OUT), auth.session.value)

        repository.emitSession("late-uid")
        runCurrent()
        assertEquals(AuthSession.SignedIn("late-uid"), auth.session.value)
    }

    @Test
    fun pendingSignInTimesOutAndCancellationReleasesSubmissionWithoutAnError() = runTest {
        val auth = createSignedOutViewModel()
        runCurrent()
        enterCredentials(auth)

        auth.signIn()
        runCurrent()
        assertTrue(auth.loginForm.value.isSubmitting)
        advanceTimeBy(AuthViewModel.AUTH_OPERATION_TIMEOUT_MS)
        runCurrent()
        assertFalse(auth.loginForm.value.isSubmitting)
        assertEquals(AuthProblem.TIMED_OUT, auth.loginForm.value.problem)

        repository.signInAction = { throw CancellationException("request cancelled") }
        auth.signIn()
        runCurrent()
        assertFalse(auth.loginForm.value.isSubmitting)
        assertNull(auth.loginForm.value.problem)
        assertEquals(AuthSession.SignedOut, auth.session.value)
    }

    @Test
    fun logoutUsesRepositoryAndOnlyClearsSessionWhenConfirmed() = runTest {
        val auth = createSignedOutViewModel()
        runCurrent()
        enterCredentials(auth)
        auth.signIn()
        runCurrent()
        repository.emitSession("signed-in-uid")
        runCurrent()
        assertEquals("", auth.loginForm.value.password)

        repository.signOutAction = { throw AuthFailure(AuthFailure.Reason.NETWORK) }
        auth.signOut()
        runCurrent()
        assertEquals(AuthSession.SignedIn("signed-in-uid"), auth.session.value)
        assertEquals(AuthProblem.NETWORK, auth.logout.value.problem)

        repository.signOutAction = {}
        auth.signOut()
        auth.signOut()
        runCurrent()
        assertEquals(2, repository.signOutCalls)
        assertTrue(auth.logout.value.isSubmitting)
        assertEquals(AuthSession.SignedIn("signed-in-uid"), auth.session.value)
        repository.emitSession(null)
        runCurrent()
        assertEquals(AuthSession.SignedOut, auth.session.value)
        assertEquals(LoginFormState(), auth.loginForm.value)
        assertEquals(LogoutState(), auth.logout.value)
    }

    private fun createViewModel(): AuthViewModel =
        AuthViewModel(repository).also { viewModel = it }

    private fun createSignedOutViewModel(): AuthViewModel {
        repository.emitSession(null)
        return createViewModel()
    }

    private fun enterCredentials(auth: AuthViewModel) {
        auth.updateEmail("  $email  ")
        auth.updatePassword(password)
    }

    private class FakeAuthRepository : AuthRepository {
        private val sessions = MutableSharedFlow<String?>(replay = 1)
        var observationFailure: Exception? = null
        var signInAction: suspend () -> Unit = {}
        var signOutAction: suspend () -> Unit = {}
        var signInCalls = 0
        var signOutCalls = 0
        var credentials: Pair<String, String>? = null

        override fun observeSession() = flow {
            observationFailure?.let { throw it }
            emitAll(sessions)
        }

        fun emitSession(userId: String?) {
            check(sessions.tryEmit(userId))
        }

        override suspend fun signIn(email: String, password: String) {
            signInCalls++
            credentials = email to password
            signInAction()
        }

        override suspend fun signOut() {
            signOutCalls++
            signOutAction()
        }

        override suspend fun sendPasswordReset(email: String) = error("Outside ID-01")
        override suspend fun registerHighSchoolStudent(displayName: String, email: String, password: String) =
            error("Outside ID-01")
    }
}
