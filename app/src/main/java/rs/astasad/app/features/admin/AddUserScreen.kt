package rs.astasad.app.features.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import rs.astasad.app.R
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.AdminUserAction
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaTextField
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun AdminUserEditorScreen(
    state: AdminUserEditorState,
    onChange: (AdminUserField, (AdminUserForm) -> AdminUserForm) -> Unit,
    onSave: () -> Unit,
    onReload: () -> Unit,
    onStatus: (AdminUserAction) -> Unit,
    onOnboarding: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
            .padding(AstaDimens.screenPadding),
        verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)
    ) {
        state.notice?.let { Text(stringResource(it), style = MaterialTheme.typography.titleMedium) }
        if (state.loading) {
            CircularProgressIndicator()
            Text(stringResource(R.string.admin_users_loading))
            return@Column
        }
        val user = state.user
        if (!state.creating && user == null) {
            state.error?.let { AstaErrorMessage(stringResource(it)) }
            AstaButton(stringResource(R.string.auth_retry), onReload)
            return@Column
        }
        if (user != null) {
            val status = when {
                user.deactivated && user.authEnabled -> R.string.admin_users_disable_pending
                user.deactivated -> R.string.admin_users_deactivated
                user.provisioning -> R.string.admin_users_provisioning
                !user.authEnabled -> R.string.admin_users_auth_disabled
                else -> user.profile.status.labelId()
            }
            Text(stringResource(status), style = MaterialTheme.typography.titleMedium)
            if (state.self) Text(stringResource(R.string.admin_users_self))
        }

        AdminUserFields(state, onChange)
        state.error?.let { AstaErrorMessage(stringResource(it)) }
        if (state.stale) AstaButton(stringResource(R.string.admin_users_reload), onReload)
        if (state.busy) {
            CircularProgressIndicator()
            Text(stringResource(R.string.admin_users_working))
        }
        if (state.canEdit) {
            AstaButton(
                stringResource(if (state.creating) R.string.add_user_submit else R.string.admin_users_save),
                onSave, Modifier.fillMaxWidth()
            )
        }
        if (user != null && !state.self && !state.stale && !user.provisioning) {
            if (!user.deactivated && user.authEnabled && user.profile.status == AccountStatus.ACTIVE) {
                OutlinedButton(onClick = onOnboarding, enabled = !state.busy, shape = MaterialTheme.shapes.medium) {
                    Text(stringResource(R.string.admin_users_invite))
                }
            }
            AdminUserStatusActions(state, onStatus)
        }
    }
}

@Composable
private fun AdminUserFields(
    state: AdminUserEditorState,
    onChange: (AdminUserField, (AdminUserForm) -> AdminUserForm) -> Unit
) {
    val form = state.form
    AstaTextField(
        form.name, { value -> onChange(AdminUserField.NAME) { it.copy(name = value) } },
        stringResource(R.string.add_user_name), Modifier.fillMaxWidth(), state.canEdit,
        errorMessage = state.fields[AdminUserField.NAME]?.let { stringResource(it) }
    )
    AstaTextField(
        form.email, { value -> onChange(AdminUserField.EMAIL) { it.copy(email = value) } },
        stringResource(R.string.add_user_email), Modifier.fillMaxWidth(), state.canEdit && state.creating,
        errorMessage = state.fields[AdminUserField.EMAIL]?.let { stringResource(it) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email)
    )
    val role = form.role
    AdminUserPicker(
        stringResource(role?.labelId() ?: R.string.admin_users_choose_role),
        UserRole.entries, enabled = state.canEdit,
        onSelect = { value -> onChange(AdminUserField.ROLE) { it.copy(role = value) } }
    ) { stringResource(it.labelId()) }
    state.fields[AdminUserField.ROLE]?.let { AstaErrorMessage(stringResource(it)) }

    val school = state.schools.firstOrNull { it.id == form.schoolId }
    if (state.schools.isNotEmpty()) {
        AdminUserPicker(
            school?.name ?: stringResource(R.string.admin_users_pick_school), listOf(null) + state.schools,
            enabled = state.canEdit, onSelect = { value -> onChange(AdminUserField.SCHOOL) { it.copy(schoolId = value?.id.orEmpty()) } }
        ) { it?.name ?: stringResource(R.string.admin_users_no_school) }
    }
    AstaTextField(
        form.schoolId, { value -> onChange(AdminUserField.SCHOOL) { it.copy(schoolId = value) } },
        stringResource(R.string.admin_users_school_id), Modifier.fillMaxWidth(), state.canEdit,
        errorMessage = state.fields[AdminUserField.SCHOOL]?.let { stringResource(it) }
    )
    if (!state.creating) {
        AstaTextField(
            form.phone, { value -> onChange(AdminUserField.PHONE) { it.copy(phone = value) } },
            stringResource(R.string.admin_users_phone), Modifier.fillMaxWidth(), state.canEdit,
            errorMessage = state.fields[AdminUserField.PHONE]?.let { stringResource(it) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
        )
    }
}

@Composable
private fun AdminUserStatusActions(state: AdminUserEditorState, onStatus: (AdminUserAction) -> Unit) {
    val user = state.user ?: return
    var confirmation by rememberSaveable { mutableStateOf<AdminUserAction?>(null) }
    val actions = buildList {
        if (!user.deactivated && user.profile.status == AccountStatus.ACTIVE) add(AdminUserAction.BAN)
        if (!user.deactivated && user.profile.status == AccountStatus.BANNED && user.authEnabled) add(AdminUserAction.REACTIVATE)
        if (!user.deactivated || user.authEnabled) add(AdminUserAction.DEACTIVATE)
    }
    for (action in actions) {
        val label = if (action == AdminUserAction.DEACTIVATE && user.deactivated) R.string.admin_users_disable_retry else action.label()
        OutlinedButton(
            onClick = { confirmation = action }, enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
        ) { Text(stringResource(label)) }
    }

    val selected = confirmation ?: return
    if (selected !in actions) return
    AlertDialog(
        onDismissRequest = { confirmation = null },
        title = { Text(stringResource(selected.label())) },
        text = { Text(stringResource(selected.confirmation())) },
        confirmButton = {
            TextButton(onClick = {
                confirmation = null
                onStatus(selected)
            }, enabled = !state.busy) { Text(stringResource(R.string.activity_edit_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = { confirmation = null }) { Text(stringResource(R.string.activity_edit_keep)) }
        }
    )
}

private fun AdminUserAction.label() = when (this) {
    AdminUserAction.BAN -> R.string.admin_users_ban
    AdminUserAction.REACTIVATE -> R.string.admin_users_reactivate
    AdminUserAction.DEACTIVATE -> R.string.admin_users_remove
}

private fun AdminUserAction.confirmation() = when (this) {
    AdminUserAction.BAN -> R.string.admin_users_ban_confirmation
    AdminUserAction.REACTIVATE -> R.string.admin_users_reactivate_confirmation
    AdminUserAction.DEACTIVATE -> R.string.admin_users_remove_confirmation
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun AddUserScreenPreview() {
    AstaTheme {
        AdminUserEditorScreen(
            AdminUserEditorState(
                creating = true,
                form = AdminUserForm("Primer korisnika", "primer@example.invalid", UserRole.PROFESSOR, "skola")
            ),
            onChange = { _, _ -> }, onSave = {}, onReload = {}, onStatus = {}, onOnboarding = {}
        )
    }
}
