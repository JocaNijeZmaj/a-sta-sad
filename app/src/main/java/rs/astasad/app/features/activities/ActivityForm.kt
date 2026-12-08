package rs.astasad.app.features.activities

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.repository.ActivityDetails

internal data class ActivityCreateForm(
    val title: String = "",
    val description: String = "",
    val type: ActivityType? = null,
    val startsAt: String = "",
    val endsAt: String = "",
    val location: String = "",
    val capacity: String = "",
    val cost: String = ""
)

internal enum class ActivityCreateField { TITLE, DESCRIPTION, TYPE, SCHOOL, START, END, LOCATION, CAPACITY, COST }

internal fun PromoActivity.toActivityForm() = ActivityCreateForm(
    title = title, description = description, type = type,
    startsAt = formatActivityFormTime(startsAt), endsAt = formatActivityFormTime(endsAt),
    location = location, capacity = capacity.toString(), cost = BigDecimal.valueOf(costMinorUnits, 2).toPlainString().replace('.', ',')
)

internal fun formatActivityFormTime(value: Instant): String = dateFormat.format(value.atZone(eventZone))

internal fun ActivityCreateForm.validatedDetails(
    errors: MutableMap<ActivityCreateField, Int>,
    original: PromoActivity? = null
): ActivityDetails? {
    val start = original?.startsAt?.takeIf { formatActivityFormTime(it) == startsAt } ?: parseActivityTime(startsAt)
    val end = original?.endsAt?.takeIf { formatActivityFormTime(it) == endsAt } ?: parseActivityTime(endsAt)
    val seats = capacity.trim().toIntOrNull()?.takeIf { it > 0 }
    val price = parseActivityCost(cost)

    if (title.isBlank()) errors[ActivityCreateField.TITLE] = R.string.activity_create_required
    if (description.isBlank()) errors[ActivityCreateField.DESCRIPTION] = R.string.activity_create_required
    if (type == null) errors[ActivityCreateField.TYPE] = R.string.activity_create_type_required
    if (start == null) errors[ActivityCreateField.START] = R.string.activity_create_date_invalid
    if (end == null) errors[ActivityCreateField.END] = R.string.activity_create_date_invalid
    else if (start != null && end <= start) errors[ActivityCreateField.END] = R.string.activity_create_end_invalid
    if (location.isBlank()) errors[ActivityCreateField.LOCATION] = R.string.activity_create_required
    if (seats == null) errors[ActivityCreateField.CAPACITY] = R.string.activity_create_capacity_invalid
    if (price == null) errors[ActivityCreateField.COST] = R.string.activity_create_cost_invalid
    if (errors.isNotEmpty() || type == null || start == null || end == null || seats == null || price == null) return null

    return ActivityDetails(
        original?.title?.takeIf { it == title } ?: title.trim(),
        original?.description?.takeIf { it == description } ?: description.trim(),
        type, start, end,
        original?.location?.takeIf { it == location } ?: location.trim(),
        seats, price
    )
}

private val dateFormat = DateTimeFormatter.ofPattern("dd.MM.uuuu. HH:mm", Locale.forLanguageTag("sr-Latn-RS"))
    .withResolverStyle(ResolverStyle.STRICT)
private val eventZone = ZoneId.of("Europe/Belgrade")
private val costFormat = Regex("[0-9]+(?:[,.][0-9]{1,2})?")

internal fun parseActivityTime(input: String): Instant? {
    val local = try {
        LocalDateTime.parse(input.trim(), dateFormat)
    } catch (_: DateTimeParseException) {
        return null
    }
    val offset = eventZone.rules.getValidOffsets(local).singleOrNull() ?: return null
    return local.toInstant(offset).takeIf { it.atOffset(ZoneOffset.UTC).year in 1..9999 }
}

private fun parseActivityCost(input: String): Long? {
    val amount = input.trim()
    if (!costFormat.matches(amount)) return null
    return try {
        BigDecimal(amount.replace(',', '.')).movePointRight(2).longValueExact()
    } catch (_: ArithmeticException) {
        null
    }
}

