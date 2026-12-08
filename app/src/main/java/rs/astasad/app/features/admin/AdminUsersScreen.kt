package rs.astasad.app.features.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import java.time.Instant
import rs.astasad.app.R
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaCard
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaTextField
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun AdminUsersScreen(
    state: AdminUsersState,
    onSearch: (String) -> Unit,
    onRole: (UserRole?) -> Unit,
    onStatus: (AccountStatus?) -> Unit,
    onLoad: () -> Unit,
    onCreate: () -> Unit,
    usesInvitations: Boolean = false,
    onOpen: (String) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(AstaDimens.screenPadding),
        verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)
    ) {
        item {
            AstaButton(stringResource(if (usesInvitations) R.string.invitation_create else R.string.add_user_title), onCreate, Modifier.fillMaxWidth())
        }
        item {
            AstaTextField(state.search, onSearch, stringResource(R.string.admin_users_search), Modifier.fillMaxWidth())
        }
        item {
            AdminUserPicker(
                state.role?.let { stringResource(it.labelId()) } ?: stringResource(R.string.admin_users_all_roles),
                listOf(null) + UserRole.entries, onSelect = onRole
            ) { role -> stringResource(role?.labelId() ?: R.string.admin_users_all_roles) }
        }
        item {
            AdminUserPicker(
                state.status?.let { stringResource(it.labelId()) } ?: stringResource(R.string.admin_users_all_statuses),
                listOf(null) + AccountStatus.entries, onSelect = onStatus
            ) { status -> stringResource(status?.labelId() ?: R.string.admin_users_all_statuses) }
        }
        if (state.hasMore) {
            item { Text(stringResource(R.string.admin_users_loaded_scope), style = MaterialTheme.typography.bodySmall) }
        }
        if (state.invalidCount > 0) {
            item { AstaErrorMessage(stringResource(R.string.admin_users_invalid_rows, state.invalidCount)) }
        }
        val matches = state.matchingUsers
        items(matches, key = UserProfile::id) { user ->
            AstaCard(modifier = Modifier.fillMaxWidth()) {
                Text(user.displayName, style = MaterialTheme.typography.titleMedium)
                Text(user.email, style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.admin_users_summary, stringResource(user.role.labelId()), stringResource(user.status.labelId())),
                    style = MaterialTheme.typography.bodySmall
                )
                val school = user.schoolId?.let { state.schoolNames[it] ?: it }
                    ?: stringResource(R.string.admin_users_no_school)
                Text(school, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { onOpen(user.id) }, shape = MaterialTheme.shapes.medium) {
                    Text(stringResource(R.string.admin_users_open))
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                val error = state.error
                when {
                    state.loading -> {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.admin_users_loading))
                    }
                    error != null -> {
                        AstaErrorMessage(stringResource(error))
                        AstaButton(stringResource(R.string.auth_retry), onLoad)
                    }
                    else -> {
                        if (matches.isEmpty()) Text(stringResource(R.string.admin_users_empty))
                        if (state.hasMore) AstaButton(stringResource(R.string.activities_load_more), onLoad)
                    }
                }
            }
        }
    }
}

@Composable
internal fun <T> AdminUserPicker(
    label: String,
    options: List<T>,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
    display: @Composable (T) -> String
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(
            onClick = { expanded = true }, modifier = Modifier.fillMaxWidth(),
            enabled = enabled, shape = MaterialTheme.shapes.medium
        ) { Text(label) }
        DropdownMenu(expanded = enabled && expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(display(option)) }, onClick = {
                    expanded = false
                    onSelect(option)
                })
            }
        }
    }
}

internal fun UserRole.labelId() = when (this) {
    UserRole.ADMIN -> R.string.admin_role_admin
    UserRole.PROFESSOR -> R.string.admin_role_professor
    UserRole.STUDENT -> R.string.admin_role_student
    UserRole.HIGHSCHOOL_STUDENT -> R.string.admin_role_highschool
}

internal fun AccountStatus.labelId() = when (this) {
    AccountStatus.ACTIVE -> R.string.admin_status_active
    AccountStatus.BANNED -> R.string.admin_status_blocked
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun AdminUsersPreview() {
    AstaTheme {
        val user = UserProfile(
            "primer", "Primer korisnika", "primer@example.invalid",
            UserRole.PROFESSOR, AccountStatus.ACTIVE, Instant.EPOCH, "skola"
        )
        AdminUsersScreen(
            AdminUsersState(users = listOf(user), schoolNames = mapOf("skola" to "Akademija Svetionik"), loading = false),
            onSearch = {}, onRole = {}, onStatus = {}, onLoad = {}, onCreate = {}, onOpen = {}
        )
    }
}
