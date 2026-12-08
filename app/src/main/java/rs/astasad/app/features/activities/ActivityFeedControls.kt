package rs.astasad.app.features.activities

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.repository.ActivityOrder
import rs.astasad.app.ui.components.AstaTextField
import rs.astasad.app.ui.components.activityTypeLabel
import rs.astasad.app.ui.theme.AstaDimens

@Composable
internal fun ActivityFeedControls(state: ActivityFeedState, onChange: (ActivityFeedFilters) -> Unit) {
    val filters = state.filters
    Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
        AstaTextField(
            value = filters.search,
            onValueChange = { onChange(filters.copy(search = it)) },
            label = stringResource(R.string.activities_search),
            modifier = Modifier.fillMaxWidth()
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
            val allSchools = stringResource(R.string.activities_all_schools)
            val schoolChoices = listOf(null to allSchools) + state.schoolOptions.map { it.id to it.name }
            FilterMenu(
                label = schoolChoices.firstOrNull { it.first == filters.schoolId }?.second ?: allSchools,
                selected = filters.schoolId != null,
                choices = schoolChoices,
                onSelect = { onChange(filters.copy(schoolId = it)) }
            )
            val allTypes = stringResource(R.string.activities_all_types)
            val typeChoices = listOf(null to allTypes) + ActivityType.entries.map { it to activityTypeLabel(it) }
            FilterMenu(
                label = filters.type?.let { activityTypeLabel(it) } ?: allTypes,
                selected = filters.type != null,
                choices = typeChoices,
                onSelect = { onChange(filters.copy(type = it)) }
            )
            val dates = ActivityDateFilter.entries.map { it to stringResource(when (it) {
                ActivityDateFilter.ALL -> R.string.activities_all_dates
                ActivityDateFilter.UPCOMING -> R.string.activities_upcoming
                ActivityDateFilter.PAST -> R.string.activities_past
            }) }
            FilterMenu(
                label = dates.first { it.first == filters.date }.second,
                selected = filters.date != ActivityDateFilter.ALL,
                choices = dates,
                onSelect = { onChange(filters.copy(date = it)) }
            )
            val orders = listOf(
                ActivityOrder.ASCENDING to stringResource(R.string.activities_earliest_first),
                ActivityOrder.DESCENDING to stringResource(R.string.activities_latest_first)
            )
            FilterMenu(
                label = orders.first { it.first == filters.order }.second,
                selected = filters.order != ActivityOrder.ASCENDING,
                choices = orders,
                onSelect = { onChange(filters.copy(order = it)) }
            )
        }
        if (filters != ActivityFeedFilters()) {
            TextButton(onClick = { onChange(ActivityFeedFilters()) }) {
                Text(stringResource(R.string.activities_reset_filters))
            }
        }
    }
}

@Composable
private fun <T> FilterMenu(
    label: String,
    selected: Boolean,
    choices: List<Pair<T, String>>,
    onSelect: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selected,
            onClick = { open = true },
            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { (value, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = {
                    open = false
                    onSelect(value)
                })
            }
        }
    }
}
