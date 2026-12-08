package rs.astasad.app.features.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import rs.astasad.app.R
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaPlaceholderContent
import rs.astasad.app.ui.components.AstaTextField
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun LoginScreen(
    form: LoginFormState,
    onEmailChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onSignIn: () -> Unit,
    onInvitation: (() -> Unit)? = null
) {
    Box(Modifier.imePadding()) {
        AstaPlaceholderContent(
            title = stringResource(R.string.app_name),
            description = stringResource(R.string.auth_sign_in_description)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                AstaTextField(
                    value = form.email,
                    onValueChange = onEmailChange,
                    label = stringResource(R.string.auth_email),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !form.isSubmitting,
                    errorMessage = form.emailError?.let { stringResource(it) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email)
                )
                AstaTextField(
                    value = form.password,
                    onValueChange = onPasswordChange,
                    label = stringResource(R.string.auth_password),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !form.isSubmitting,
                    errorMessage = form.passwordError?.let { stringResource(it) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation()
                )
                form.problem?.let { AstaErrorMessage(stringResource(it.messageId)) }
            }
            AstaButton(
                label = stringResource(if (form.isSubmitting) R.string.auth_signing_in else R.string.auth_sign_in),
                onClick = onSignIn,
                enabled = !form.isSubmitting
            )
            if (onInvitation != null) {
                TextButton(onClick = onInvitation, enabled = !form.isSubmitting) {
                    Text(stringResource(R.string.invitation_have_code))
                }
            }
            if (form.isSubmitting) CircularProgressIndicator()
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun LoginScreenPreview() {
    AstaTheme {
        LoginScreen(LoginFormState(), onEmailChange = {}, onPasswordChange = {}, onSignIn = {})
    }
}

@Preview(showBackground = true)
@Composable
private fun LoginErrorPreview() {
    AstaTheme {
        LoginScreen(
            LoginFormState(problem = AuthProblem.INVALID_CREDENTIALS),
            onEmailChange = {},
            onPasswordChange = {},
            onSignIn = {}
        )
    }
}
