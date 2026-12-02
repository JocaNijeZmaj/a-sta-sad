package rs.astasad.app.features.activities

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import java.time.Instant
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.Enrollment
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.EnrollmentStatus
import rs.astasad.app.data.model.knownReservations
import rs.astasad.app.data.repository.RosterParticipant
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaCard
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaTextField
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun ParticipantManagementScreen(
    state: ParticipantManagementState,
    onRefresh: () -> Unit,
    onMore: () -> Unit,
    onEmailChanged: (String) -> Unit,
    onLookup: () -> Unit,
    onAdd: () -> Unit,
    onRemove: (RosterParticipant) -> Unit,
    onCapacity: (String) -> Unit
) {
    var removing by remember { mutableStateOf<RosterParticipant?>(null) }
    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(AstaDimens.screenPadding),
        verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)
    ) {
        item("feedback") {
            state.errorId?.let { AstaErrorMessage(stringResource(it)) }
            state.noticeId?.let { Text(stringResource(it), style = MaterialTheme.typography.titleMedium) }
            if (state.waiting) {
                CircularProgressIndicator()
                Text(stringResource(if (state.loading) R.string.roster_loading else R.string.roster_working))
            }
            if (state.blocked || !state.waiting && state.activity == null) {
                if (state.errorId != R.string.roster_unavailable) {
                    AstaButton(stringResource(R.string.auth_retry), onClick = onRefresh, enabled = !state.waiting)
                }
            } else if (!state.waiting && state.activity != null) {
                TextButton(onClick = onRefresh) { Text(stringResource(R.string.roster_refresh)) }
            }
        }
        if (state.activity != null) {
            item("capacity") { RosterCapacity(state, onCapacity) }
            if (state.canAdd) {
                item("lookup") { RosterLookup(state, onEmailChanged, onLookup, onAdd) }
            } else {
                item("add-unavailable") {
                    val activity = state.activity
                    val reason = when {
                        activity.status != ActivityStatus.PUBLISHED -> R.string.roster_add_closed
                        activity.knownReservations() == activity.capacity -> R.string.activity_full
                        else -> R.string.roster_add_closed
                    }
                    Text(stringResource(reason))
                }
            }
            if (state.rows.isEmpty() && !state.loading) {
                item("empty") { Text(stringResource(R.string.roster_empty)) }
            }
            items(state.rows, key = { "participant:${it.enrollment.id}" }) { participant ->
                val row = participant.enrollment
                AstaCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                        Text(participant.displayName ?: stringResource(R.string.roster_unknown_name), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(row.status.rosterLabel()), style = MaterialTheme.typography.bodyMedium)
                        row.cancellationReason?.let { Text(stringResource(R.string.enrollment_saved_reason, it)) }
                        row.completionNote?.let { Text(stringResource(R.string.enrollment_saved_note, it)) }
                        if (row.status == EnrollmentStatus.ACTIVE) {
                            TextButton(onClick = { removing = participant }, enabled = state.canWrite) {
                                Text(stringResource(R.string.roster_remove))
                            }
                        }
                    }
                }
            }
            if (state.next != null) {
                item("more") {
                    AstaButton(stringResource(R.string.activities_load_more), onClick = onMore, enabled = !state.waiting && !state.blocked)
                }
            }
        }
    }

    removing?.let { participant ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.roster_remove)) },
            text = { Text(stringResource(R.string.roster_remove_confirmation)) },
            confirmButton = {
                TextButton(enabled = state.canWrite, onClick = {
                    removing = null
                    onRemove(participant)
                }) { Text(stringResource(R.string.activity_edit_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { removing = null }) { Text(stringResource(R.string.activity_edit_keep)) }
            }
        )
    }
}

@Composable
private fun RosterCapacity(state: ParticipantManagementState, onCapacity: (String) -> Unit) {
    val activity = state.activity ?: return
    var input by rememberSaveable(activity.id, activity.capacity) { mutableStateOf(activity.capacity.toString()) }
    val reserved = activity.knownReservations()
    AstaCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
            Text(activity.title, style = MaterialTheme.typography.titleMedium)
            if (reserved != null) {
                Text(stringResource(R.string.roster_capacity_summary, reserved, activity.capacity, activity.capacity - reserved))
            } else Text(stringResource(R.string.activity_detail_enrollment_unknown))
            if (activity.status != ActivityStatus.REMOVED) {
                AstaTextField(
                    value = input, onValueChange = { input = it },
                    label = stringResource(R.string.activity_detail_capacity),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = state.canWrite,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
                AstaButton(
                    stringResource(R.string.roster_save_capacity), onClick = { onCapacity(input) },
                    enabled = state.canWrite && input.trim().toIntOrNull() != activity.capacity
                )
            }
        }
    }
}

@Composable
private fun RosterLookup(
    state: ParticipantManagementState,
    onEmailChanged: (String) -> Unit,
    onLookup: () -> Unit,
    onAdd: () -> Unit
) {
    AstaCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
            AstaTextField(
                value = state.email, onValueChange = onEmailChanged,
                label = stringResource(R.string.roster_email),
                modifier = Modifier.fillMaxWidth(), enabled = state.canWrite,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email)
            )
            AstaButton(stringResource(R.string.roster_lookup), onClick = onLookup, enabled = state.canWrite && state.email.isNotBlank())
            state.candidate?.let { candidate ->
                Text(candidate.displayName, style = MaterialTheme.typography.titleMedium)
                AstaButton(stringResource(R.string.roster_add), onClick = onAdd, enabled = state.canWrite)
            }
        }
    }
}

private fun EnrollmentStatus.rosterLabel(): Int = when (this) {
    EnrollmentStatus.ACTIVE -> R.string.roster_status_active
    EnrollmentStatus.CANCELLED -> R.string.activity_enrollment_cancelled
    EnrollmentStatus.COMPLETED -> R.string.activity_enrollment_completed
}

@Preview(showBackground = true)
@Composable
private fun ParticipantManagementPreview() {
    val start = Instant.parse("2026-12-12T10:00:00Z")
    val activity = PromoActivity(
        "primer", "skola", "profesor", "Radionica elektronike", "Obilazak laboratorije",
        ActivityType.WORKSHOP, start, start.plusSeconds(3600), "Laboratorija",
        6, 0, ActivityStatus.PUBLISHED, Instant.EPOCH, Instant.EPOCH, reservedSeatCount = 1
    )
    val enrollment = Enrollment(
        "prijava", activity.id, "ucesnik", EnrollmentStatus.ACTIVE, Instant.EPOCH, Instant.EPOCH
    )
    AstaTheme {
        ParticipantManagementScreen(
            ParticipantManagementState(
                activity = activity, rows = listOf(RosterParticipant(enrollment, "Primer učesnika")), canAdd = true
            ), {}, {}, {}, {}, {}, {}, {}
        )
    }
}
