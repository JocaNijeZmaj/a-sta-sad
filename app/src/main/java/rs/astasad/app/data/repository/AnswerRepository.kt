package rs.astasad.app.data.repository

import java.time.Instant
import java.util.UUID
import rs.astasad.app.data.model.Answer

/** Reads return visible answers. The backend resolves the author from the authenticated session. */
interface AnswerRepository {
    suspend fun listAnswers(questionId: String, sort: AnswerSort = AnswerSort.NEWEST): List<Answer>
    suspend fun listAnswerPage(
        questionId: String, sort: AnswerSort = AnswerSort.NEWEST, after: AnswerCursor? = null
    ): AnswerPage

    suspend fun getAnswer(questionId: String, answerId: String): Answer?

    /** Use a stable ID for each publication so its outcome can be checked without another write. */
    suspend fun createAnswer(questionId: String, body: String, answerId: String = UUID.randomUUID().toString()): Answer
    suspend fun updateOwnAnswer(answerId: String, body: String, expectedUpdatedAt: Instant)
    suspend fun deleteOwnAnswer(answerId: String, expectedUpdatedAt: Instant)

    /** Requires administrator authorization. */
    suspend fun hideAnswer(answerId: String)
}

enum class AnswerSort {
    NEWEST,
    MOST_HELPFUL
}


data class AnswerCursor(val createdAt: Instant, val id: String, val upvoteCount: Int)
data class AnswerPage(val answers: List<Answer>, val next: AnswerCursor? = null)

internal const val ANSWER_BODY_MAX = 3000
