package rs.astasad.app.features.profile

import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import rs.astasad.app.R
import rs.astasad.app.features.auth.LogoutState
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaPlaceholderContent
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun ProfileScreen(logout: LogoutState, onSignOut: () -> Unit, onMyEnrollments: (() -> Unit)? = null) {
    AstaPlaceholderContent(
        title = stringResource(R.string.profile_title),
        description = stringResource(R.string.profile_placeholder)
    ) {
        if (onMyEnrollments != null) {
            AstaButton(stringResource(R.string.my_enrollments_title), onClick = onMyEnrollments, enabled = !logout.isSubmitting)
        }
        logout.problem?.let { AstaErrorMessage(stringResource(it.messageId)) }
        AstaButton(
            label = stringResource(if (logout.isSubmitting) R.string.auth_signing_out else R.string.auth_sign_out),
            onClick = onSignOut,
            enabled = !logout.isSubmitting
        )
        if (logout.isSubmitting) CircularProgressIndicator()
    }
}

@Preview(showBackground = true)
@Composable
private fun ProfileScreenPreview() {
    AstaTheme {
        ProfileScreen(LogoutState(), onSignOut = {})
    }
}
