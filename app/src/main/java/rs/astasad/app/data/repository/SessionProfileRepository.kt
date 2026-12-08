package rs.astasad.app.data.repository

import kotlinx.coroutines.flow.Flow
import rs.astasad.app.data.model.UserProfile

internal interface SessionProfileRepository {
    /** Observes the profile of the current Auth user and releases the listener on cancellation. */
    fun observeOwnProfile(): Flow<ProfileObservation>
}

internal sealed interface ProfileObservation {
    data object Unverified : ProfileObservation
    data object Missing : ProfileObservation
    data object Invalid : ProfileObservation
    data object AccessDenied : ProfileObservation
    data class Verified(val profile: UserProfile) : ProfileObservation
}
