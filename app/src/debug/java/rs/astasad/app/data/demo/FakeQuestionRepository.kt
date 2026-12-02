package rs.astasad.app.data.demo

import java.util.Locale
import rs.astasad.app.data.model.Question
import rs.astasad.app.data.repository.QuestionDetails
import rs.astasad.app.data.repository.QuestionCursor
import rs.astasad.app.data.repository.QuestionPage
import rs.astasad.app.data.repository.matchesQuestionSearch
import rs.astasad.app.data.repository.QuestionRepository

internal class FakeQuestionRepository : QuestionRepository {
    private val withCounts = DemoData.publishedQuestions.map { question ->
        question.copy(publishedAnswerCount = DemoData.visibleAnswers.count { it.questionId == question.id })
    }

    override suspend fun listQuestions(search: String?, tag: String?, schoolId: String?): List<Question> =
        listQuestionPage(tag, schoolId).questions.filter { it.matchesQuestionSearch(search.orEmpty().trim()) }

    override suspend fun listQuestionPage(tag: String?, schoolId: String?, after: QuestionCursor?): QuestionPage {
        val normalizedTag = tag?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val loaded = withCounts
            .filter { question ->
                (schoolId == null || question.schoolId == schoolId) &&
                    (normalizedTag == null || normalizedTag in question.tags) &&
                    (after == null || question.createdAt < after.createdAt ||
                        (question.createdAt == after.createdAt && question.id < after.id))
            }
            .sortedWith(compareByDescending(Question::createdAt).thenByDescending(Question::id))
        val page = loaded.take(DEMO_PAGE_SIZE)
        val next = if (loaded.size > page.size) page.last().let { QuestionCursor(it.createdAt, it.id) } else null
        return QuestionPage(page, next)
    }

    override suspend fun getQuestion(questionId: String): Question? =
        withCounts.firstOrNull { it.id == questionId }

    override suspend fun createQuestion(details: QuestionDetails): Question = unsupportedDemoOperation()
    override suspend fun updateOwnQuestion(questionId: String, details: QuestionDetails): Unit =
        unsupportedDemoOperation()

    override suspend fun acceptAnswer(questionId: String, answerId: String): Unit = unsupportedDemoOperation()
    override suspend fun hideQuestion(questionId: String): Unit = unsupportedDemoOperation()
}
