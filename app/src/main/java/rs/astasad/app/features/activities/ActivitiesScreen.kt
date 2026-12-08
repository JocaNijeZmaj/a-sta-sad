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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import rs.astasad.app.R
import rs.astasad.app.ui.components.AstaActivityCard
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.theme.AstaDimens

@Composable
internal fun ActivitiesScreen(
    state: ActivityFeedState,
    onRetry: () -> Unit,
    onFiltersChange: (ActivityFeedFilters) -> Unit,
    onLoadMore: () -> Unit,
    onActivityClick: ((String) -> Unit)? = null
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(AstaDimens.screenPadding),
        verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)
    ) {
        item(key = "filters") { ActivityFeedControls(state, onFiltersChange) }
        if (!state.isLoading && (state.errorMessageId == null || state.hasMore)) {
            item(key = "count") {
                Text(stringResource(R.string.activities_match_count, state.items.size), style = MaterialTheme.typography.titleMedium)
                if (state.hasMore) {
                    Text(
                        stringResource(R.string.activities_search_scope),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        items(state.items, key = { "activity:${it.activity.id}" }) { item ->
            AstaActivityCard(
                activity = item.activity,
                schoolName = item.schoolName,
                onClick = onActivityClick?.let { open -> { open(item.activity.id) } }
            )
        }
        item(key = "status") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val error = state.errorMessageId
                when {
                    error != null -> {
                        AstaErrorMessage(stringResource(error))
                        AstaButton(stringResource(R.string.auth_retry), onClick = onRetry)
                    }
                    state.isLoading || state.isLoadingMore -> {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.activities_loading), style = MaterialTheme.typography.bodyMedium)
                    }
                    else -> {
                        if (state.items.isEmpty()) {
                            val message = when {
                                state.hasMore -> R.string.activities_no_loaded_matches
                                state.filters == ActivityFeedFilters() -> R.string.activities_empty
                                else -> R.string.activities_no_matches
                            }
                            Text(stringResource(message), style = MaterialTheme.typography.bodyMedium)
                        }
                        if (state.hasMore) {
                            AstaButton(stringResource(R.string.activities_load_more), onClick = onLoadMore)
                        } else if (state.items.isEmpty() && state.filters == ActivityFeedFilters()) {
                            AstaButton(stringResource(R.string.activities_refresh), onClick = onRetry)
                        }
                    }
                }
            }
        }
    }
}
