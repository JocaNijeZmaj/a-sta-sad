package rs.astasad.app.features.auth

import androidx.lifecycle.viewModelScope
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.ProfileObservation
import rs.astasad.app.data.repository.SessionProfileRepository

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileSessionViewModelTest {
    private val auth = MutableStateFlow<AuthSession>(AuthSession.Checking)
    private val profiles = FakeProfiles()
    private lateinit var viewModel: ProfileSessionViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun signedOutAndCheckingDoNotWatchFirestore() = runTest {
        start()
        runCurrent()
        auth.value = AuthSession.SignedOut
        runCurrent()
        assertNull(viewModel.session.value)
        assertEquals(0, profiles.subscriptions)
    }

    @Test
    fun restoredSessionRequiresServerConfirmationForEveryRole() = runTest {
        auth.value = AuthSession.SignedIn("viewer")
        start()
        runCurrent()
        assertEquals(ProfileState.Loading, state)
        for (role in UserRole.entries) {
            val user = profile(role = role)
            profiles.next.value = ProfileObservation.Verified(user)
            runCurrent()
            assertEquals(ProfileState.Active(user), state)
        }
        assertEquals(1, profiles.subscriptions)
    }

    @Test
    fun missingInvalidDeniedAndMismatchedProfilesStayRestricted() = runTest {
        startSignedIn()
        val cases = listOf(
            ProfileObservation.Missing to ProfileState.Missing,
            ProfileObservation.Invalid to ProfileState.Invalid,
            ProfileObservation.AccessDenied to ProfileState.AccessDenied,
            ProfileObservation.Verified(profile(uid = "another-user")) to ProfileState.Invalid
        )
        for ((observation, expected) in cases) {
            profiles.next.value = observation
            runCurrent()
            assertEquals(expected, state)
        }
    }

    @Test
    fun roleAndBanChangesTakeEffectWithoutReauthenticating() = runTest {
        startSignedIn()
        val professor = profile(role = UserRole.PROFESSOR)
        profiles.next.value = ProfileObservation.Verified(professor)
        runCurrent()
        val student = professor.copy(role = UserRole.STUDENT)
        profiles.next.value = ProfileObservation.Verified(student)
        runCurrent()
        assertEquals(ProfileState.Active(student), state)
        profiles.next.value = ProfileObservation.Verified(student.copy(status = AccountStatus.BANNED))
        runCurrent()
        assertEquals(ProfileState.Banned, state)
        assertEquals(1, profiles.subscriptions)
    }

    @Test
    fun unavailableServiceTimesOutAndOfflineSnapshotsRevokeConfirmedAccess() = runTest {
        startSignedIn()
        runCurrent()
        advanceTimeBy(ProfileSessionViewModel.PROFILE_CHECK_TIMEOUT_MS)
        runCurrent()
        assertEquals(ProfileState.Unavailable, state)
        val user = profile()
        profiles.next.value = ProfileObservation.Verified(user)
        runCurrent()
        assertEquals(ProfileState.Active(user), state)
        profiles.next.value = ProfileObservation.Unverified
        runCurrent()
        assertEquals(ProfileState.Unavailable, state)
        assertEquals(1, profiles.subscriptions)
    }

    @Test
    fun failureRequiresRetryAndLogoutClearsStateAndCancelsListener() = runTest {
        profiles.failure = IllegalStateException("Offline")
        startSignedIn()
        runCurrent()
        assertEquals(ProfileState.Unavailable, state)
        profiles.failure = null
        profiles.next.value = ProfileObservation.Verified(profile())
        viewModel.retryProfile()
        runCurrent()
        assertEquals(ProfileState.Active(profile()), state)
        assertEquals(2, profiles.subscriptions)

        auth.value = AuthSession.SignedOut
        runCurrent()
        assertEquals(2, profiles.closed)
        assertNull(viewModel.session.value)
    }

    private val state get() = viewModel.session.value?.state

    private fun startSignedIn() {
        auth.value = AuthSession.SignedIn("viewer")
        start()
    }

    private fun start() {
        viewModel = ProfileSessionViewModel(auth, profiles)
    }

    private fun profile(uid: String = "viewer", role: UserRole = UserRole.STUDENT) =
        UserProfile(uid, "Demo", "viewer@example.invalid", role, AccountStatus.ACTIVE, Instant.EPOCH,
            schoolId = if (role == UserRole.PROFESSOR) "school" else null)

    private class FakeProfiles : SessionProfileRepository {
        val next = MutableStateFlow<ProfileObservation>(ProfileObservation.Unverified)
        var failure: Exception? = null
        var subscriptions = 0
        var closed = 0

        override fun observeOwnProfile() = flow {
            subscriptions++
            try {
                failure?.let { throw it }
                emitAll(next)
            } finally {
                closed++
            }
        }
    }
}
