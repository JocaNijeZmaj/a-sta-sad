package rs.astasad.app.features.activities

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import java.time.Instant
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.ui.components.AstaActivityCard
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.activityStatusLabel
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActivityManagementScreen(
    state: ActivityManagementState,
    notice: Int?,
    onStatus: (ActivityStatus) -> Unit,
    onDate: (ActivityDateFilter) -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onOpen: (String) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(AstaDimens.screenPadding),
        verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)
    ) {
        notice?.let { message ->
            item("notice") { Text(stringResource(message), style = MaterialTheme.typography.titleMedium) }
        }
        item("filters") {
            Column {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                    ActivityStatus.entries.forEach { status ->
                        FilterChip(state.status == status, { onStatus(status) }, { Text(activityStatusLabel(status)) })
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                    ActivityDateFilter.entries.forEach { date ->
                        FilterChip(state.date == date, { onDate(date) }, { Text(stringResource(date.managementLabel())) })
                    }
                }
                if (state.hasMore && state.date != ActivityDateFilter.ALL) {
                    Text(stringResource(R.string.activity_manage_loaded_period), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        items(state.items, key = { "managed:${it.activity.id}" }) { item ->
            AstaActivityCard(item.activity, item.schoolName ?: item.activity.schoolId) { onOpen(item.activity.id) }
        }
        item("result") {
            Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                when {
                    state.loading -> {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.activities_loading))
                    }
                    state.error != null -> {
                        AstaErrorMessage(stringResource(state.error))
                        AstaButton(stringResource(R.string.auth_retry), onClick = onRetry)
                    }
                    else -> {
                        if (state.items.isEmpty()) {
                            val message = if (state.hasMore) R.string.activities_no_loaded_matches
                                else R.string.activity_manage_empty
                            Text(stringResource(message), style = MaterialTheme.typography.bodyMedium)
                        }
                        if (state.hasMore) {
                            AstaButton(stringResource(R.string.activities_load_more), onClick = onLoadMore)
                        }
                    }
                }
            }
        }
    }
}

private fun ActivityDateFilter.managementLabel(): Int = when (this) {
    ActivityDateFilter.ALL -> R.string.activity_manage_all_dates
    ActivityDateFilter.UPCOMING -> R.string.activity_manage_unfinished
    ActivityDateFilter.PAST -> R.string.activity_manage_finished
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun ActivityManagementPreview() {
    val activity = PromoActivity(
        "primer", "skola", "profesor", "Dan otvorenih vrata", "Obilazak kabineta",
        ActivityType.SCHOOL_TOUR, Instant.parse("2026-12-15T09:00:00Z"), Instant.parse("2026-12-15T11:00:00Z"),
        "Glavna zgrada", 20, 0, ActivityStatus.CANCELLED, Instant.EPOCH, Instant.EPOCH, reservedSeatCount = 3
    )
    AstaTheme {
        ActivityManagementScreen(
            ActivityManagementState(
                ActivityStatus.CANCELLED, loading = false, items = listOf(ActivityFeedItem(activity, "Akademija Svetionik"))
            ),
            notice = R.string.activity_cancelled_success,
            onStatus = {}, onDate = {}, onRetry = {}, onLoadMore = {}, onOpen = {}
        )
    }
}
