package rs.astasad.app.data.demo

import java.time.Instant
import rs.astasad.app.data.model.Answer
import rs.astasad.app.data.repository.AnswerCursor
import rs.astasad.app.data.repository.AnswerPage
import rs.astasad.app.data.repository.AnswerRepository
import rs.astasad.app.data.repository.AnswerSort

internal class FakeAnswerRepository : AnswerRepository {
    private val answers = DemoData.visibleAnswers.map { answer ->
        answer.copy(upvoteCount = DemoData.votes.count { it.answerId == answer.id })
    }

    override suspend fun listAnswers(questionId: String, sort: AnswerSort): List<Answer> =
        listAnswerPage(questionId, sort).answers

    override suspend fun listAnswerPage(questionId: String, sort: AnswerSort, after: AnswerCursor?): AnswerPage {
        fun Answer.cursor() = AnswerCursor(createdAt, id, upvoteCount)
        val newest = compareByDescending(AnswerCursor::createdAt).thenByDescending(AnswerCursor::id)
        val order = when (sort) {
            AnswerSort.NEWEST -> newest
            AnswerSort.MOST_HELPFUL -> compareByDescending(AnswerCursor::upvoteCount).then(newest)
        }
        val loaded = answers.filter { it.questionId == questionId && (after == null || order.compare(it.cursor(), after) > 0) }
            .sortedWith(compareBy(order) { it.cursor() })
        val page = loaded.take(DEMO_PAGE_SIZE)
        return AnswerPage(page, if (loaded.size > page.size) page.last().cursor() else null)
    }

    override suspend fun getAnswer(questionId: String, answerId: String): Answer? =
        answers.firstOrNull { it.questionId == questionId && it.id == answerId }

    override suspend fun createAnswer(questionId: String, body: String, answerId: String): Answer = unsupportedDemoOperation()
    override suspend fun updateOwnAnswer(answerId: String, body: String, expectedUpdatedAt: Instant): Unit = unsupportedDemoOperation()
    override suspend fun deleteOwnAnswer(answerId: String, expectedUpdatedAt: Instant): Unit = unsupportedDemoOperation()
    override suspend fun hideAnswer(answerId: String): Unit = unsupportedDemoOperation()
}
