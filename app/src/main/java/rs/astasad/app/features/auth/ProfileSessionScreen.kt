package rs.astasad.app.features.auth

import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import rs.astasad.app.R
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaPlaceholderContent
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun ProfileSessionScreen(
    state: ProfileState,
    logout: LogoutState,
    onRetry: () -> Unit,
    onLogout: () -> Unit,
    invitation: (@Composable () -> Unit)? = null
) {
    val message = when (state) {
        ProfileState.Loading -> R.string.session_profile_loading
        ProfileState.Missing -> R.string.session_profile_missing
        ProfileState.Invalid -> R.string.session_profile_invalid
        ProfileState.AccessDenied -> R.string.session_profile_denied
        ProfileState.Unavailable -> R.string.session_profile_unavailable
        ProfileState.Banned -> R.string.session_profile_banned
        is ProfileState.Active -> return
    }
    AstaPlaceholderContent(
        title = stringResource(R.string.session_profile_title),
        description = stringResource(message)
    ) {
        when (state) {
            ProfileState.Loading -> CircularProgressIndicator()
            ProfileState.Banned -> Unit
            ProfileState.Missing -> if (invitation != null) invitation() else {
                AstaButton(stringResource(R.string.auth_retry), onRetry, enabled = !logout.isSubmitting)
            }
            else -> AstaButton(
                label = stringResource(R.string.auth_retry),
                onClick = onRetry,
                enabled = !logout.isSubmitting
            )
        }
        logout.problem?.let { AstaErrorMessage(stringResource(it.messageId)) }
        AstaButton(
            label = stringResource(if (logout.isSubmitting) R.string.auth_signing_out else R.string.auth_sign_out),
            onClick = onLogout,
            enabled = !logout.isSubmitting
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun ProfileSessionScreenPreview() {
    AstaTheme { ProfileSessionScreen(ProfileState.Banned, LogoutState(), onRetry = {}, onLogout = {}) }
}
