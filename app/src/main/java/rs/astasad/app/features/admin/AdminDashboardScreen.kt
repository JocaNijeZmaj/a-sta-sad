package rs.astasad.app.features.admin

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import rs.astasad.app.R
import rs.astasad.app.ui.components.AstaAppScaffold
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaCard
import rs.astasad.app.ui.components.AstaPlaceholderContent
import rs.astasad.app.ui.theme.AstaTheme

@Composable
fun AdminDashboardScreen(
    onCreateActivity: (() -> Unit)? = null,
    onManageActivities: (() -> Unit)? = null,
    onManageUsers: (() -> Unit)? = null,
    onArchiveCatalog: (() -> Unit)? = null
) {
    AstaPlaceholderContent(
        title = stringResource(R.string.admin_dashboard_title),
        description = stringResource(R.string.admin_dashboard_description)
    ) {
        if (onCreateActivity != null) {
            AstaButton(
                stringResource(R.string.activity_create_title), onClick = onCreateActivity,
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (onManageActivities != null) {
            OutlinedButton(
                onClick = onManageActivities, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
            ) { Text(stringResource(R.string.activity_manage_title)) }
        }
        if (onManageUsers != null) {
            AstaButton(
                stringResource(R.string.admin_users_title), onClick = onManageUsers,
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (onArchiveCatalog != null) {
            OutlinedButton(
                onClick = onArchiveCatalog, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
            ) { Text(stringResource(R.string.catalog_archive_title)) }
        }
        if (onManageUsers == null) AstaCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.admin_dashboard_section),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                stringResource(R.string.admin_dashboard_placeholder),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun AdminDashboardScreenPreview() {
    AstaTheme {
        AstaAppScaffold(title = null, bottomBar = {}) { modifier ->
            Box(modifier) {
                AdminDashboardScreen(onCreateActivity = {}, onManageActivities = {}, onManageUsers = {}, onArchiveCatalog = {})
            }
        }
    }
}
