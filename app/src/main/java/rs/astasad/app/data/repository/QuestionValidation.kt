package rs.astasad.app.data.repository

import java.util.Locale
import rs.astasad.app.data.repository.QuestionFailure.Reason

internal const val QUESTION_TITLE_MAX = 120
internal const val QUESTION_BODY_MAX = 3000
internal const val QUESTION_TAG_MAX = 24
internal const val QUESTION_TAG_COUNT = 5

private val tagPattern = Regex("[a-z0-9čćžšđ]+([ -][a-z0-9čćžšđ]+)*")
internal fun String.normalizedQuestionTag(): String = trim().lowercase(Locale.ROOT)
internal fun String.isQuestionTag(): Boolean = length <= QUESTION_TAG_MAX && matches(tagPattern)

internal fun QuestionDetails.validatedQuestion(): QuestionDetails {
    val clean = copy(title = title.trim(), body = body.trim(), tags = tags.map { it.normalizedQuestionTag() })
    if (clean.title.isBlank() || clean.title.length > QUESTION_TITLE_MAX ||
        clean.body.isBlank() || clean.body.length > QUESTION_BODY_MAX ||
        clean.tags.size > QUESTION_TAG_COUNT || !clean.tags.all { it.isQuestionTag() } ||
        clean.tags.distinct().size != clean.tags.size
    ) throw QuestionFailure(Reason.INVALID_INPUT)
    return clean
}
