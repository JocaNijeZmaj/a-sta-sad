package rs.astasad.app.features.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.repository.ProfileObservation
import rs.astasad.app.data.repository.SessionProfileRepository

internal sealed interface ProfileState {
    data object Loading : ProfileState
    data object Missing : ProfileState
    data object Invalid : ProfileState
    data object AccessDenied : ProfileState
    data object Unavailable : ProfileState
    data object Banned : ProfileState
    data class Active(val profile: UserProfile) : ProfileState
}

internal data class ProfileSession(val userId: String, val state: ProfileState)

internal class ProfileSessionViewModel(
    authSession: StateFlow<AuthSession>,
    private val repository: SessionProfileRepository
) : ViewModel() {
    private val retry = MutableStateFlow(0)
    private val _session = MutableStateFlow<ProfileSession?>(null)
    val session = _session.asStateFlow()

    init {
        viewModelScope.launch {
            authSession.combine(retry, ::Pair).collectLatest { (auth, _) ->
                if (auth is AuthSession.SignedIn) observeProfile(auth.userId)
                else _session.value = null
            }
        }
    }

    fun retryProfile() {
        when (_session.value?.state) {
            ProfileState.Unavailable, ProfileState.AccessDenied, ProfileState.Missing, ProfileState.Invalid ->
                retry.update { it + 1 }
            else -> Unit
        }
    }

    private suspend fun observeProfile(uid: String) = coroutineScope {
        fun show(state: ProfileState) {
            _session.value = ProfileSession(uid, state)
        }

        show(ProfileState.Loading)
        val startupTimeout = launch {
            delay(PROFILE_CHECK_TIMEOUT_MS)
            show(ProfileState.Unavailable)
        }
        try {
            repository.observeOwnProfile().collect { observation ->
                if (observation == ProfileObservation.Unverified) {
                    if (_session.value?.state is ProfileState.Active) show(ProfileState.Unavailable)
                    return@collect
                }
                startupTimeout.cancel()
                show(when (observation) {
                    is ProfileObservation.Verified -> if (observation.profile.id != uid) {
                        ProfileState.Invalid
                    } else when (observation.profile.status) {
                        AccountStatus.ACTIVE -> ProfileState.Active(observation.profile)
                        AccountStatus.BANNED -> ProfileState.Banned
                    }
                    ProfileObservation.Missing -> ProfileState.Missing
                    ProfileObservation.Invalid -> ProfileState.Invalid
                    ProfileObservation.AccessDenied -> ProfileState.AccessDenied
                    ProfileObservation.Unverified -> ProfileState.Unavailable
                })
            }
            if (_session.value?.state is ProfileState.Active || _session.value?.state == ProfileState.Loading) {
                show(ProfileState.Unavailable)
            }
        } catch (failure: CancellationException) {
            if (currentCoroutineContext().isActive) show(ProfileState.Unavailable)
            throw failure
        } catch (_: Exception) {
            show(ProfileState.Unavailable)
        } finally {
            startupTimeout.cancel()
        }
    }

    companion object {
        internal const val PROFILE_CHECK_TIMEOUT_MS = 10_000L
    }
}
