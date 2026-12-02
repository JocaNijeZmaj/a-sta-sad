package rs.astasad.app.features.activities

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityTimeSlot
import rs.astasad.app.data.model.MAX_ACTIVITY_TIME_SLOTS
import rs.astasad.app.data.model.scheduledTerms
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaCard
import rs.astasad.app.ui.components.AstaTextField
import rs.astasad.app.ui.components.activitySchedule
import rs.astasad.app.ui.theme.AstaDimens

@Composable
internal fun ActivityScheduleEditor(
    state: ActivityEditState,
    onOpen: (ActivityTimeSlot?) -> Unit,
    onChange: (String, String) -> Unit,
    onClose: () -> Unit,
    onSave: () -> Unit,
    onRemove: (ActivityTimeSlot) -> Unit
) {
    val terms = state.activity?.scheduledTerms() ?: return
    val enabled = state.canChangeSchedule
    var removingId by rememberSaveable { mutableStateOf<String?>(null) }
    Text(stringResource(R.string.activity_slots_title), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.activity_slots_shared), style = MaterialTheme.typography.bodySmall)
    if (state.hasChanges) Text(stringResource(R.string.activity_slots_save_activity_first))
    if (terms.size == 1) Text(stringResource(R.string.activity_slots_keep_one))
    if (terms.size == MAX_ACTIVITY_TIME_SLOTS) Text(stringResource(R.string.activity_slots_limit, MAX_ACTIVITY_TIME_SLOTS))
    terms.forEach { slot ->
        AstaCard(modifier = Modifier.fillMaxWidth()) {
            Column {
                Text(activitySchedule(slot.startsAt, slot.endsAt))
                Row {
                    TextButton(onClick = { onOpen(slot) }, enabled = enabled) {
                        Text(stringResource(R.string.activity_slots_edit))
                    }
                    if (terms.size > 1) {
                        TextButton(onClick = { removingId = slot.id }, enabled = enabled) {
                            Text(stringResource(R.string.activity_slots_remove))
                        }
                    }
                }
            }
        }
    }
    AstaButton(
        stringResource(R.string.activity_slots_add), onClick = { onOpen(null) },
        enabled = enabled && terms.size < MAX_ACTIVITY_TIME_SLOTS
    )
    if (state.scheduleSaved) Text(stringResource(R.string.activity_slots_saved))
    state.scheduleDraft?.let { draft ->
        val hint = stringResource(R.string.activity_create_date_hint)
        AlertDialog(
            onDismissRequest = onClose,
            title = { Text(stringResource(if (draft.existing == null) R.string.activity_slots_add else R.string.activity_slots_edit)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                    AstaTextField(
                        draft.start, { onChange(it, draft.end) }, stringResource(R.string.activity_create_start),
                        modifier = Modifier.fillMaxWidth(), supportingText = hint,
                        errorMessage = draft.startError?.let { stringResource(it) }
                    )
                    AstaTextField(
                        draft.end, { onChange(draft.start, it) }, stringResource(R.string.activity_create_end),
                        modifier = Modifier.fillMaxWidth(), supportingText = hint,
                        errorMessage = draft.endError?.let { stringResource(it) }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onSave, enabled = enabled) { Text(stringResource(R.string.activity_edit_save)) }
            },
            dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.activity_edit_keep)) } }
        )
    }
    val removal = terms.firstOrNull { it.id == removingId }
    if (removal != null) {
        AlertDialog(
            onDismissRequest = { removingId = null },
            title = { Text(stringResource(R.string.activity_slots_remove)) },
            text = { Text(stringResource(R.string.activity_slots_remove_confirmation, activitySchedule(removal.startsAt, removal.endsAt))) },
            confirmButton = {
                TextButton(onClick = {
                    removingId = null
                    onRemove(removal)
                }, enabled = enabled && terms.size > 1) {
                    Text(stringResource(R.string.activity_edit_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { removingId = null }) { Text(stringResource(R.string.activity_edit_keep)) }
            }
        )
    }
}
