package rs.astasad.app.features.forum

import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import rs.astasad.app.R
import rs.astasad.app.data.demo.FakeAnswerRepository
import rs.astasad.app.data.demo.FakeQuestionRepository
import rs.astasad.app.data.demo.FakeSchoolRepository
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.Answer
import rs.astasad.app.data.model.ForumContentStatus
import rs.astasad.app.data.model.Question
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.AnswerCursor
import rs.astasad.app.data.repository.AnswerFailure
import rs.astasad.app.data.repository.AnswerPage
import rs.astasad.app.data.repository.AnswerRepository
import rs.astasad.app.data.repository.AnswerSort
import rs.astasad.app.data.repository.QuestionRepository

@OptIn(ExperimentalCoroutinesApi::class)
class QuestionDetailViewModelTest {
    private val date = Instant.parse("2026-12-04T12:00:00Z")
    private val original = Question("q", "asker", "Naslov", "Pitanje", ForumContentStatus.PUBLISHED, date, date)
    private val own = Answer("own", "q", "signed-in", "Prvi odgovor", ForumContentStatus.PUBLISHED, date, date)
    private val other = own.copy(id = "other", authorId = "another-viewer", upvoteCount = 1)
    private val cursor = AnswerCursor(date, own.id, 0)
    private var question: Question? = original
    private var load: suspend (AnswerCursor?) -> AnswerPage = { AnswerPage(emptyList()) }
    private var write: suspend () -> Unit = {}
    private var lookup: (String) -> Answer? = { null }
    private val requestedQuestions = mutableListOf<String>()
    private val reads = mutableListOf<Pair<AnswerSort, AnswerCursor?>>()
    private val publishes = mutableListOf<Pair<String, String>>()
    private val edits = mutableListOf<Triple<String, String, Instant>>()
    private val removals = mutableListOf<Pair<String, Instant>>()

    private val questions = object : QuestionRepository by FakeQuestionRepository() {
        override suspend fun getQuestion(questionId: String): Question? {
            requestedQuestions += questionId
            return question
        }
    }

    private val answers = object : AnswerRepository by FakeAnswerRepository() {
        override suspend fun listAnswerPage(questionId: String, sort: AnswerSort, after: AnswerCursor?): AnswerPage {
            assertEquals("q", questionId)
            reads += sort to after
            return load(after)
        }

        override suspend fun getAnswer(questionId: String, answerId: String) = lookup(answerId)

        override suspend fun createAnswer(questionId: String, body: String, answerId: String): Answer {
            publishes += answerId to body
            write()
            return own.copy(id = answerId, body = body)
        }

        override suspend fun updateOwnAnswer(answerId: String, body: String, expectedUpdatedAt: Instant) {
            edits += Triple(answerId, body, expectedUpdatedAt)
            write()
        }

        override suspend fun deleteOwnAnswer(answerId: String, expectedUpdatedAt: Instant) {
            removals += answerId to expectedUpdatedAt
            write()
        }
    }

    @Before fun setUp() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test
    fun loadsTheRequestedQuestionAndResetsTheCursorWhenSorting() = runTest {
        load = { after -> if (after == null) AnswerPage(listOf(own), cursor) else AnswerPage(listOf(other)) }
        val model = model()
        assertTrue(model.state.value.loading)
        runCurrent()
        assertEquals(listOf("q"), requestedQuestions)
        assertEquals(listOf(own), model.state.value.answers)
        model.loadMore()
        runCurrent()
        assertEquals(listOf(own, other), model.state.value.answers)
        assertEquals(AnswerSort.NEWEST to cursor, reads.last())
        model.selectSort(AnswerSort.MOST_HELPFUL)
        runCurrent()
        assertEquals(AnswerSort.MOST_HELPFUL to null, reads.last())
        assertEquals(listOf(own), model.state.value.answers)
        assertFalse(model.state.value.loading)
    }

    @Test
    fun handlesMissingHiddenAndFailedReadsAndRecoversOnRetry() = runTest {
        question = null
        val model = model()
        runCurrent()
        assertTrue(model.state.value.missing)
        assertTrue(reads.isEmpty())
        question = original.copy(status = ForumContentStatus.HIDDEN)
        model.retry()
        runCurrent()
        assertTrue(model.state.value.missing)
        question = original
        load = { throw AnswerFailure(AnswerFailure.Reason.UNAVAILABLE) }
        model.retry()
        runCurrent()
        assertEquals(R.string.activities_error_network, model.state.value.error)
        load = { AnswerPage(listOf(own)) }
        model.retry()
        runCurrent()
        assertEquals(listOf(own), model.state.value.answers)
        assertNull(model.state.value.error)
    }

    @Test
    fun onlyEligibleRolesCanPublishAndDuplicateTapsShareOneRequest() = runTest {
        for (role in listOf(UserRole.ADMIN, UserRole.HIGHSCHOOL_STUDENT)) {
            val model = model(role)
            runCurrent()
            model.changeDraft("Tekst")
            model.submit()
        }
        val readOnly = model(writesAvailable = false)
        runCurrent()
        readOnly.changeDraft("Tekst")
        readOnly.submit()
        assertTrue(publishes.isEmpty())

        val pending = CompletableDeferred<Unit>()
        write = { pending.await() }
        val model = model(UserRole.PROFESSOR)
        runCurrent()
        model.submit()
        assertEquals(R.string.answer_invalid_body, model.state.value.writeError)
        model.changeDraft(" Odgovor ")
        model.submit()
        model.submit()
        runCurrent()
        assertTrue(model.state.value.saving)
        assertEquals("Odgovor", publishes.single().second)
        question = original.copy(publishedAnswerCount = 1)
        load = { AnswerPage(listOf(own)) }
        pending.complete(Unit)
        runCurrent()
        assertEquals(R.string.answer_published, model.state.value.notice)
        assertEquals(1, model.state.value.question?.publishedAnswerCount)
        assertEquals(listOf(own), model.state.value.answers)
    }

    @Test
    fun uncertainPublicationChecksTheSameIdWithoutRepeatingTheWrite() = runTest {
        val model = model()
        runCurrent()
        write = { throw AnswerFailure(AnswerFailure.Reason.WRITE_UNCERTAIN) }
        model.changeDraft("Odgovor")
        model.submit()
        runCurrent()
        assertTrue(model.state.value.draft.uncertain)
        model.changeDraft("Drugo")
        model.submit()
        runCurrent()
        assertTrue(model.state.value.draft.uncertain)
        val (id, body) = publishes.single()
        lookup = { requested ->
            assertEquals(id, requested)
            own.copy(id = id, body = body)
        }
        model.submit()
        runCurrent()
        assertEquals(1, publishes.size)
        assertFalse(model.state.value.draft.uncertain)
        assertEquals(R.string.answer_published, model.state.value.notice)
    }

    @Test
    fun uncertainRemovalChecksVisibilityWithoutRepeatingTheWrite() = runTest {
        load = { AnswerPage(listOf(own)) }
        val model = model()
        runCurrent()
        write = { throw AnswerFailure(AnswerFailure.Reason.WRITE_UNCERTAIN) }
        lookup = { own }
        model.remove(own)
        runCurrent()
        model.submit()
        runCurrent()
        assertEquals(own, model.state.value.uncertainRemoval)
        lookup = { requested -> assertEquals(own.id, requested); null }
        model.submit()
        runCurrent()
        assertNull(model.state.value.uncertainRemoval)
        assertEquals(R.string.answer_removed, model.state.value.notice)
        assertEquals(1, removals.size)
    }

    @Test
    fun ownershipAndExactRevisionApplyToEditsAndRemoval() = runTest {
        load = { AnswerPage(listOf(own, other)) }
        val model = model()
        runCurrent()
        model.startEdit(other)
        model.remove(other)
        assertNull(model.state.value.draft.existing)
        assertTrue(removals.isEmpty())
        model.startEdit(own)
        model.changeDraft("Izmenjen tekst")
        model.submit()
        runCurrent()
        assertEquals(Triple(own.id, "Izmenjen tekst", own.updatedAt), edits.single())
        val edited = own.copy(body = "Izmenjen tekst", updatedAt = date.plusSeconds(1))
        load = { AnswerPage(listOf(edited, other)) }
        model.refresh()
        runCurrent()
        model.remove(edited)
        runCurrent()
        assertEquals(edited.id to edited.updatedAt, removals.single())
        assertEquals(R.string.answer_removed, model.state.value.notice)
    }

    private fun model(role: UserRole = UserRole.STUDENT, writesAvailable: Boolean = true) =
        QuestionDetailViewModel(
            "q", UserProfile("signed-in", "Viewer", "demo@example.invalid", role, AccountStatus.ACTIVE, date),
            questions, answers, FakeSchoolRepository(), writesAvailable
        )
}
