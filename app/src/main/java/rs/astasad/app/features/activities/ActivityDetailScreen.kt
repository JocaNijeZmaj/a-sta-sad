package rs.astasad.app.features.activities

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.Instant
import java.util.Locale
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.EnrollmentStatus
import rs.astasad.app.data.model.ActivityTimeSlot
import rs.astasad.app.data.model.scheduledTerms
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaCard
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaTextField
import rs.astasad.app.ui.components.activitySchedule
import rs.astasad.app.ui.components.activityStatusLabel
import rs.astasad.app.ui.components.activityTypeLabel
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun ActivityDetailScreen(
    state: ActivityDetailState,
    onRetry: () -> Unit,
    onEnroll: () -> Unit,
    onCheckEnrollment: () -> Unit,
    onChangeEnrollment: (OwnEnrollmentAction, String) -> Unit,
    onEditActivity: ((String) -> Unit)? = null,
    onManageRoster: ((String) -> Unit)? = null,
    @StringRes notice: Int? = null,
    invitation: ActivityInvitationUi = ActivityInvitationUi(),
    onGenerateInvitation: () -> Unit = {}
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(AstaDimens.screenPadding),
        verticalArrangement = Arrangement.spacedBy(AstaDimens.sectionSpacing)
    ) {
        if (notice != null) {
            AstaCard(modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(notice), style = MaterialTheme.typography.titleMedium)
            }
        }
        when (state) {
            ActivityDetailState.Loading -> {
                CircularProgressIndicator()
                Text(stringResource(R.string.activity_detail_loading), style = MaterialTheme.typography.bodyMedium)
            }
            ActivityDetailState.NotFound -> {
                Text(stringResource(R.string.activity_detail_missing), style = MaterialTheme.typography.bodyMedium)
                AstaButton(stringResource(R.string.auth_retry), onClick = onRetry)
            }
            is ActivityDetailState.Error -> {
                AstaErrorMessage(stringResource(state.messageId))
                AstaButton(stringResource(R.string.auth_retry), onClick = onRetry)
            }
            is ActivityDetailState.Content ->
                ActivityDetailBody(
                    state.details, onEditActivity, onManageRoster, onEnroll, onCheckEnrollment, onChangeEnrollment,
                    invitation, onGenerateInvitation
                )
            is ActivityDetailState.RestrictedEnrollment -> {
                Text(stringResource(R.string.enrollment_activity_unavailable), style = MaterialTheme.typography.titleMedium)
                EnrollmentPanel(state.enrollment, onEnroll, onCheckEnrollment, onChangeEnrollment)
            }
        }
    }
}

@Composable
private fun ActivityDetailBody(
    details: ActivityDetailContent,
    onEditActivity: ((String) -> Unit)?,
    onManageRoster: ((String) -> Unit)?,
    onEnroll: () -> Unit,
    onCheckEnrollment: () -> Unit,
    onChangeEnrollment: (OwnEnrollmentAction, String) -> Unit,
    invitation: ActivityInvitationUi,
    onGenerateInvitation: () -> Unit
) {
    val activity = details.activity
    val typography = MaterialTheme.typography
    Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
        Text(activity.title, style = typography.headlineSmall)
        Text(
            stringResource(
                R.string.activity_card_metadata, activityTypeLabel(activity.type), activityStatusLabel(activity.status)
            ),
            style = typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(activity.description, style = typography.bodyMedium)
    }

    AstaCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
            ActivityDetailField(R.string.activity_detail_school, details.schoolName ?: stringResource(R.string.activity_school_unavailable))
            details.organizerName?.let { ActivityDetailField(R.string.activity_detail_organizer, it) }
            val terms = activity.scheduledTerms()
            Text(
                stringResource(if (terms.size == 1) R.string.activity_detail_schedule else R.string.activity_slots_title),
                style = typography.labelLarge
            )
            terms.forEach { Text(activitySchedule(it.startsAt, it.endsAt), style = typography.bodyMedium) }
            if (terms.size > 1) Text(stringResource(R.string.activity_slots_shared), style = typography.bodySmall)
            ActivityDetailField(R.string.activity_detail_location, activity.location)
            val price = if (activity.costMinorUnits == 0L) stringResource(R.string.activity_detail_free)
                else stringResource(R.string.activity_detail_price_rsd, activityPriceAmount(activity.costMinorUnits))
            ActivityDetailField(R.string.activity_detail_cost, price)
        }
    }

    AstaCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
            val unknown = stringResource(R.string.activity_detail_unknown)
            ActivityDetailField(R.string.activity_detail_capacity, activity.capacity.toString())
            ActivityDetailField(R.string.activity_detail_reserved, details.reservations?.toString() ?: unknown)
            ActivityDetailField(R.string.activity_detail_remaining, details.unreservedSeats?.toString() ?: unknown)
            details.enrollment?.let { EnrollmentPanel(it, onEnroll, onCheckEnrollment, onChangeEnrollment) }
            if (details.enrollment?.canApply == true) InvitationPanel(invitation, onGenerateInvitation)
        }
    }

    if (details.canManageRoster && onManageRoster != null) {
        AstaButton(stringResource(R.string.roster_title), onClick = { onManageRoster(activity.id) })
    }
    if (details.canEdit && onEditActivity != null) {
        AstaButton(stringResource(R.string.activity_detail_edit), onClick = { onEditActivity(activity.id) })
    }
}

@Composable
private fun InvitationPanel(state: ActivityInvitationUi, onGenerate: () -> Unit) {
    if (state.generating) CircularProgressIndicator()
    state.errorId?.let { AstaErrorMessage(stringResource(it)) }
    if (state.expired) Text(stringResource(R.string.roster_code_expired))
    val invitation = state.invitation
    if (invitation == null) {
        AstaButton(stringResource(R.string.roster_generate_code), onGenerate, enabled = !state.generating)
    } else {
        val context = LocalContext.current
        val label = stringResource(R.string.roster_code)
        Text(stringResource(R.string.roster_code_expiry_notice))
        Text(invitation.code, style = MaterialTheme.typography.bodyMedium)
        AstaButton(stringResource(R.string.roster_copy_code), onClick = {
            val clip = ClipData.newPlainText(label, invitation.code)
            clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
        })
    }
}

@Composable
private fun EnrollmentPanel(
    enrollment: ActivityEnrollmentUi,
    onEnroll: () -> Unit,
    onCheckEnrollment: () -> Unit,
    onChangeEnrollment: (OwnEnrollmentAction, String) -> Unit
) {
    var action by rememberSaveable { mutableStateOf<OwnEnrollmentAction?>(null) }
    var text by rememberSaveable { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
        enrollment.messageId?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
        enrollment.record?.cancellationReason?.let { Text(stringResource(R.string.enrollment_saved_reason, it)) }
        enrollment.record?.completionNote?.let { Text(stringResource(R.string.enrollment_saved_note, it)) }
        enrollment.errorId?.let { AstaErrorMessage(stringResource(it)) }
        if (enrollment.busy) {
            CircularProgressIndicator()
            Text(stringResource(if (enrollment.submitting) R.string.activity_enrollment_submitting else R.string.activity_enrollment_checking))
        }
        if (enrollment.canApply || enrollment.pendingStatus == EnrollmentStatus.ACTIVE) {
            AstaButton(stringResource(R.string.activity_enrollment_apply), onEnroll, enabled = enrollment.canApply)
        }
        if (enrollment.canCancel) {
            AstaButton(stringResource(R.string.enrollment_cancel), onClick = {
                text = ""
                action = OwnEnrollmentAction.CANCEL
            })
        }
        if (enrollment.canComplete) {
            AstaButton(stringResource(R.string.enrollment_complete), onClick = {
                text = ""
                action = OwnEnrollmentAction.COMPLETE
            })
        }
        if (enrollment.canCheck) {
            AstaButton(stringResource(R.string.activity_enrollment_check), onCheckEnrollment)
        }
    }

    val selected = action ?: return
    val cancelling = selected == OwnEnrollmentAction.CANCEL
    val allowed = if (cancelling) enrollment.canCancel else enrollment.canComplete
    if (!allowed) return
    val valid = text.trim().length <= 1_000 && (!cancelling || text.isNotBlank())
    AlertDialog(
        onDismissRequest = { action = null },
        title = { Text(stringResource(if (cancelling) R.string.enrollment_cancel else R.string.enrollment_complete)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                if (cancelling) Text(stringResource(R.string.enrollment_cancel_confirmation))
                AstaTextField(
                    value = text, onValueChange = { text = it },
                    label = stringResource(if (cancelling) R.string.enrollment_cancel_reason else R.string.enrollment_completion_note),
                    modifier = Modifier.fillMaxWidth(), singleLine = false,
                    errorMessage = if (text.trim().length > 1_000) stringResource(R.string.enrollment_text_limit) else null
                )
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                val answer = text
                action = null
                text = ""
                onChangeEnrollment(selected, answer)
            }) { Text(stringResource(R.string.activity_edit_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = { action = null }) { Text(stringResource(R.string.activity_edit_keep)) }
        }
    )
}

@Composable
private fun ActivityDetailField(@StringRes label: Int, value: String) {
    Text(
        stringResource(label),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(value, style = MaterialTheme.typography.bodyMedium)
}

internal fun activityPriceAmount(minorUnits: Long): String =
    NumberFormat.getNumberInstance(Locale.forLanguageTag("sr-Latn-RS")).apply {
        minimumFractionDigits = 2
        maximumFractionDigits = 2
    }.format(BigDecimal.valueOf(minorUnits, 2))

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun ActivityDetailPreview() {
    val start = Instant.parse("2026-12-10T09:00:00Z")
    val activity = PromoActivity(
        id = "preview-activity", schoolId = "preview-school", authorId = "preview-organizer",
        title = "Radionica elektronike",
        description = "Sastavi jednostavno elektronsko kolo, isprobaj svoj prototip i razgovaraj sa studentima o njihovim projektima.",
        type = ActivityType.WORKSHOP, startsAt = start, endsAt = start.plusSeconds(7200),
        timeSlots = listOf(
            ActivityTimeSlot("one", start, start.plusSeconds(1800)),
            ActivityTimeSlot("two", start.plusSeconds(3600), start.plusSeconds(7200))
        ),
        location = "Laboratorija", capacity = 12, costMinorUnits = 0, status = ActivityStatus.PUBLISHED,
        createdAt = Instant.EPOCH, updatedAt = Instant.EPOCH, reservedSeatCount = 4
    )
    AstaTheme {
        val details = ActivityDetailContent(
            activity, "Akademija Svetionik", null, 4, 8, canEdit = false,
            enrollment = ActivityEnrollmentUi(canApply = true)
        )
        ActivityDetailScreen(
            ActivityDetailState.Content(details), onRetry = {}, onEnroll = {}, onCheckEnrollment = {},
            onChangeEnrollment = { _, _ -> }
        )
    }
}
