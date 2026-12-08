package rs.astasad.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.knownReservations
import rs.astasad.app.data.model.scheduledTerms
import rs.astasad.app.ui.theme.AstaDimens

@Composable
internal fun AstaActivityCard(activity: PromoActivity, schoolName: String?, onClick: (() -> Unit)? = null) {
    val typography = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    val type = activityTypeLabel(activity.type)
    val status = activityStatusLabel(activity.status)
    val modifier = Modifier.fillMaxWidth()
    AstaCard(modifier = if (onClick == null) modifier else modifier.clickable(onClick = onClick)) {
        Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
            Text(activity.title, style = typography.titleMedium)
            Text(schoolName ?: stringResource(R.string.activity_school_unavailable), style = typography.bodyMedium)
            Text(stringResource(R.string.activity_card_metadata, type, status), style = typography.bodySmall, color = colors.onSurfaceVariant)
            Text(activityScheduleSummary(activity), style = typography.bodyMedium)
            Text(activity.location, style = typography.bodyMedium)
            Text(activity.description, style = typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            activity.availableSeatsAt(Instant.now())?.let { seats ->
                Text(
                    if (seats == 0) stringResource(R.string.activity_full)
                    else stringResource(R.string.activity_available_capacity, seats, activity.capacity),
                    style = typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
internal fun activityTypeLabel(type: ActivityType): String = stringResource(when (type) {
    ActivityType.FAIR -> R.string.activity_type_fair
    ActivityType.SCHOOL_TOUR -> R.string.activity_type_tour
    ActivityType.WORKSHOP -> R.string.activity_type_workshop
})

@Composable
internal fun activityStatusLabel(status: ActivityStatus): String = stringResource(when (status) {
    ActivityStatus.PUBLISHED -> R.string.activity_status_published
    ActivityStatus.CANCELLED -> R.string.activity_status_cancelled
    ActivityStatus.REMOVED -> R.string.activity_status_removed
})

private val eventZone = ZoneId.of("Europe/Belgrade")
private val eventLocale = Locale.forLanguageTag("sr-Latn-RS")
private val dateAndTime = DateTimeFormatter.ofPattern("d. M. yyyy. 'u' HH:mm", eventLocale)
private val timeOnly = DateTimeFormatter.ofPattern("HH:mm", eventLocale)

@Composable
internal fun activityScheduleSummary(activity: PromoActivity): String {
    val terms = activity.scheduledTerms()
    val first = terms.first()
    val label = activitySchedule(first.startsAt, first.endsAt)
    return if (terms.size > 1) stringResource(R.string.activity_slots_summary, label, terms.size) else label
}

internal fun activitySchedule(startsAt: Instant, endsAt: Instant): String {
    val start = startsAt.atZone(eventZone)
    val end = endsAt.atZone(eventZone)
    val endFormat = if (start.toLocalDate() == end.toLocalDate()) timeOnly else dateAndTime
    return "${dateAndTime.format(start)} – ${endFormat.format(end)}"
}

internal fun PromoActivity.availableSeatsAt(now: Instant): Int? {
    val reserved = knownReservations() ?: return null
    if (status != ActivityStatus.PUBLISHED || !startsAt.isAfter(now)) return null
    return capacity - reserved
}

