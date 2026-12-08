package rs.astasad.app.features.highschool

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import rs.astasad.app.R
import rs.astasad.app.ui.components.AstaCard
import rs.astasad.app.ui.components.AstaPlaceholderContent
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun HighSchoolDashboardScreen() {
    AstaPlaceholderContent(
        title = stringResource(R.string.high_school_dashboard_title),
        description = stringResource(R.string.high_school_dashboard_description)
    ) {
        AstaCard(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.high_school_dashboard_section), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.high_school_dashboard_placeholder), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun HighSchoolDashboardPreview() {
    AstaTheme { HighSchoolDashboardScreen() }
}
