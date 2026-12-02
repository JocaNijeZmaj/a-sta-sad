package rs.astasad.app.features.activities

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import java.time.Instant
import rs.astasad.app.R
import rs.astasad.app.data.model.Enrollment
import rs.astasad.app.data.model.EnrollmentStatus
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaCard
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.activitySchedule
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun MyEnrollmentsScreen(
    state: MyEnrollmentsState,
    onRefresh: () -> Unit,
    onMore: () -> Unit,
    onOpen: (String) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(AstaDimens.screenPadding),
        verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)
    ) {
        items(state.rows, key = { it.enrollment.id }) { row ->
            AstaCard(Modifier.fillMaxWidth()) {
                Text(
                    row.activity?.title ?: stringResource(R.string.enrollment_activity_unavailable),
                    style = MaterialTheme.typography.titleMedium
                )
                if (row.activity != null) {
                    Text(activitySchedule(row.activity.startsAt, row.activity.endsAt), style = MaterialTheme.typography.bodyMedium)
                    Text(row.schoolName ?: stringResource(R.string.activity_school_unavailable), style = MaterialTheme.typography.bodyMedium)
                }
                Text(stringResource(row.enrollment.status.enrollmentStatusLabel()), style = MaterialTheme.typography.bodyMedium)
                AstaButton(stringResource(R.string.enrollment_open_detail), onClick = { onOpen(row.enrollment.activityId) })
            }
        }
        item(key = "enrollment-list-state") {
            Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                when {
                    state.loading -> {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.my_enrollments_loading))
                    }
                    state.errorId != null -> {
                        AstaErrorMessage(stringResource(state.errorId))
                        if (state.errorId != R.string.activity_enrollment_unavailable) {
                            AstaButton(stringResource(R.string.auth_retry), onClick = onRefresh)
                        }
                    }
                    else -> {
                        if (state.rows.isEmpty()) Text(stringResource(R.string.my_enrollments_empty))
                        if (state.next != null) AstaButton(stringResource(R.string.activities_load_more), onClick = onMore)
                        AstaButton(stringResource(R.string.my_enrollments_refresh), onClick = onRefresh)
                    }
                }
            }
        }
    }
}

private fun EnrollmentStatus.enrollmentStatusLabel(): Int = when (this) {
    EnrollmentStatus.ACTIVE -> R.string.activity_enrollment_active
    EnrollmentStatus.CANCELLED -> R.string.activity_enrollment_cancelled
    EnrollmentStatus.COMPLETED -> R.string.activity_enrollment_completed
}

@Preview(showBackground = true)
@Composable
private fun MyEnrollmentsPreview() {
    AstaTheme {
        MyEnrollmentsScreen(
            MyEnrollmentsState(
                rows = listOf(MyEnrollmentRow(
                    Enrollment("primer", "aktivnost", "student", EnrollmentStatus.CANCELLED, Instant.EPOCH, Instant.EPOCH), null, null
                )),
                loading = false
            ), onRefresh = {}, onMore = {}, onOpen = {}
        )
    }
}
