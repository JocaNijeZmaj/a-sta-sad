package rs.astasad.app.features.activities

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaCard
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.activitySchedule
import rs.astasad.app.ui.components.activityStatusLabel
import rs.astasad.app.ui.components.activityTypeLabel
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun ActivityDetailScreen(
    state: ActivityDetailState,
    onRetry: () -> Unit,
    onEditActivity: ((String) -> Unit)? = null,
    @StringRes notice: Int? = null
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
            is ActivityDetailState.Content -> ActivityDetailBody(state.details, onEditActivity)
        }
    }
}

@Composable
private fun ActivityDetailBody(details: ActivityDetailContent, onEditActivity: ((String) -> Unit)?) {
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
            ActivityDetailField(R.string.activity_detail_schedule, activitySchedule(activity.startsAt, activity.endsAt))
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
            details.enrollmentMessageId?.let { Text(stringResource(it), style = typography.bodyMedium) }
        }
    }

    if (details.canEdit && onEditActivity != null) {
        AstaButton(stringResource(R.string.activity_detail_edit), onClick = { onEditActivity(activity.id) })
    }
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
        location = "Laboratorija", capacity = 12, costMinorUnits = 0, status = ActivityStatus.PUBLISHED,
        createdAt = Instant.EPOCH, updatedAt = Instant.EPOCH, reservedSeatCount = 4
    )
    AstaTheme {
        val details = ActivityDetailContent(activity, "Akademija Svetionik", null, 4, 8,
            R.string.activity_detail_enrollment_open, false)
        ActivityDetailScreen(ActivityDetailState.Content(details), onRetry = {})
    }
}
