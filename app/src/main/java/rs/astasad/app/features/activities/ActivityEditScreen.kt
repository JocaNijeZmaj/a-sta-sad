package rs.astasad.app.features.activities

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.tooling.preview.Preview
import java.time.Instant
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.ActivityTimeSlot
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.activityStatusLabel
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun ActivityEditScreen(
    state: ActivityEditState,
    onFormChange: (ActivityCreateField, (ActivityCreateForm) -> ActivityCreateForm) -> Unit,
    onReload: () -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
    onOpenTerm: (ActivityTimeSlot?) -> Unit,
    onChangeTerm: (String, String) -> Unit,
    onCloseTerm: () -> Unit,
    onSaveTerm: () -> Unit,
    onRemoveTerm: (ActivityTimeSlot) -> Unit
) {
    ActivityFormLayout {
        if (state.loading) {
            CircularProgressIndicator()
            Text(stringResource(R.string.activity_detail_loading))
            return@ActivityFormLayout
        }
        val activity = state.activity
        if (activity == null) {
            state.error?.let { AstaErrorMessage(stringResource(it)) }
            AstaButton(stringResource(R.string.auth_retry), onClick = onReload)
            return@ActivityFormLayout
        }

        Text(activityStatusLabel(activity.status), style = MaterialTheme.typography.titleMedium)
        ActivityFormFields(
            state.form, state.errors, state.canChange, onFormChange, showSchedule = activity.timeSlots.isEmpty()
        ) {
            Text(stringResource(R.string.activity_detail_school), style = MaterialTheme.typography.labelLarge)
            Text(state.schoolName ?: activity.schoolId, style = MaterialTheme.typography.bodyMedium)
        }

        state.error?.let { AstaErrorMessage(stringResource(it)) }
        if (state.needsReload) {
            AstaButton(stringResource(R.string.activity_edit_reload), onClick = onReload)
            return@ActivityFormLayout
        }
        if (state.submitting) {
            CircularProgressIndicator()
            Text(stringResource(R.string.activity_edit_saving))
        }
        AstaButton(
            stringResource(R.string.activity_edit_save), onClick = onSave,
            modifier = Modifier.fillMaxWidth(), enabled = state.canChange && state.hasChanges
        )
        ActivityScheduleEditor(state, onOpenTerm, onChangeTerm, onCloseTerm, onSaveTerm, onRemoveTerm)
        ActivityStatusActions(activity.status, state.canChange, onCancel, onRemove)
    }
}

@Composable
private fun ActivityStatusActions(
    status: ActivityStatus,
    enabled: Boolean,
    onCancel: () -> Unit,
    onRemove: () -> Unit
) {
    var confirmation by rememberSaveable { mutableStateOf<ActivityEditResult?>(null) }
    if (status == ActivityStatus.PUBLISHED) {
        OutlinedButton(
            onClick = { confirmation = ActivityEditResult.CANCELLED }, enabled = enabled,
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
        ) { Text(stringResource(R.string.activity_cancel_action)) }
    }
    OutlinedButton(
        onClick = { confirmation = ActivityEditResult.REMOVED }, enabled = enabled,
        modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
    ) { Text(stringResource(R.string.activity_remove_action)) }

    val action = confirmation ?: return
    val removal = action == ActivityEditResult.REMOVED
    fun dismiss() { confirmation = null }
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text(stringResource(if (removal) R.string.activity_remove_action else R.string.activity_cancel_action)) },
        text = { Text(stringResource(if (removal) R.string.activity_remove_confirmation else R.string.activity_cancel_confirmation)) },
        confirmButton = {
            TextButton(onClick = {
                dismiss()
                if (removal) onRemove() else onCancel()
            }, enabled = enabled) { Text(stringResource(R.string.activity_edit_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = ::dismiss) { Text(stringResource(R.string.activity_edit_keep)) }
        }
    )
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun ActivityEditPreview() {
    val activity = PromoActivity(
        "primer", "skola", "profesor", "Dan otvorenih vrata", "Obilazak kabineta",
        ActivityType.SCHOOL_TOUR, Instant.parse("2026-12-15T09:00:00Z"), Instant.parse("2026-12-15T11:00:00Z"),
        "Glavna zgrada", 20, 0, ActivityStatus.PUBLISHED, Instant.EPOCH, Instant.EPOCH, reservedSeatCount = 3
    )
    AstaTheme {
        ActivityEditScreen(
            ActivityEditState(activity, "Akademija Svetionik", activity.toActivityForm(), loading = false),
            onFormChange = { _, _ -> }, onReload = {}, onSave = {}, onCancel = {}, onRemove = {},
            onOpenTerm = {}, onChangeTerm = { _, _ -> }, onCloseTerm = {}, onSaveTerm = {}, onRemoveTerm = {}
        )
    }
}
