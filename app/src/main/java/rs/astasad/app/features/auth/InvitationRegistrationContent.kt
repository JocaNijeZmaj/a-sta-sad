package rs.astasad.app.features.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import rs.astasad.app.R
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaPlaceholderContent
import rs.astasad.app.ui.components.AstaTextField
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun InvitationSignUp(model: InvitationRegistrationViewModel, onBack: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    AstaPlaceholderContent(
        stringResource(R.string.invitation_signup), stringResource(R.string.invitation_signup_instructions)
    ) {
        Column(modifier = Modifier.imePadding(), verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
            AstaTextField(state.code, model::changeCode, stringResource(R.string.invitation_code), enabled = !state.busy)
            AstaTextField(state.email, model::changeEmail, stringResource(R.string.auth_email), enabled = !state.busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            AstaTextField(state.password, model::changePassword, stringResource(R.string.auth_password), enabled = !state.busy,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            InvitationFeedback(state)
            AstaButton(stringResource(R.string.invitation_signup), model::signUp, enabled = !state.busy)
            TextButton(onClick = model::resetPassword, enabled = !state.busy) { Text(stringResource(R.string.invitation_reset)) }
            TextButton(onClick = onBack, enabled = !state.busy) { Text(stringResource(R.string.auth_sign_in)) }
        }
    }
}

@Composable
internal fun InvitationRedemption(model: InvitationRegistrationViewModel, uid: String) {
    val state by model.state.collectAsStateWithLifecycle()
    InvitationRedemptionFields(state, model::changeCode, { model.sendVerification(uid) }, { model.redeem(uid) })
}

@Composable
private fun InvitationRedemptionFields(
    state: InvitationRegistrationState, onCode: (String) -> Unit, onSend: () -> Unit, onRedeem: () -> Unit
) {
    Column(modifier = Modifier.imePadding(), verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
        Text(stringResource(R.string.invitation_verify_instructions))
        AstaTextField(state.code, onCode, stringResource(R.string.invitation_code), enabled = !state.busy)
        InvitationFeedback(state)
        TextButton(onClick = onSend, enabled = !state.busy) { Text(stringResource(R.string.invitation_send_verification)) }
        AstaButton(stringResource(R.string.invitation_redeem), onRedeem, enabled = !state.busy)
    }
}

@Composable
private fun InvitationFeedback(state: InvitationRegistrationState) {
    state.error?.let { AstaErrorMessage(stringResource(it)) }
    state.message?.let { Text(stringResource(it)) }
    if (state.busy) CircularProgressIndicator()
}

@Preview(showBackground = true)
@Composable
private fun InvitationRedemptionPreview() = AstaTheme {
    InvitationRedemptionFields(InvitationRegistrationState(), {}, {}, {})
}
