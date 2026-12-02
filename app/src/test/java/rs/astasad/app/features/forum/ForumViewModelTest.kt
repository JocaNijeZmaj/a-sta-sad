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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import rs.astasad.app.R
import rs.astasad.app.data.demo.FakeQuestionRepository
import rs.astasad.app.data.demo.FakeSchoolRepository
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.ForumContentStatus
import rs.astasad.app.data.model.Question
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.QuestionCursor
import rs.astasad.app.data.repository.QuestionDetails
import rs.astasad.app.data.repository.QuestionFailure
import rs.astasad.app.data.repository.QuestionFailure.Reason
import rs.astasad.app.data.repository.QuestionPage
import rs.astasad.app.data.repository.QuestionRepository

@OptIn(ExperimentalCoroutinesApi::class)
class ForumViewModelTest {
    private val now = Instant.parse("2026-12-02T09:00:00Z")
    private val first = question("first", "Radionica u sali")
    private val second = question("second", "PortFolio za upis")
    private val cursor = QuestionCursor(first.createdAt, first.id)
    private val reads = mutableListOf<Triple<String?, String?, QuestionCursor?>>()
    private val writes = mutableListOf<QuestionDetails>()
    private var fetch: suspend (QuestionCursor?) -> QuestionPage = { QuestionPage(emptyList()) }
    private var create: suspend () -> Question = { first }

    private val repo = object : QuestionRepository by FakeQuestionRepository() {
        override suspend fun listQuestionPage(tag: String?, schoolId: String?, after: QuestionCursor?): QuestionPage {
            reads += Triple(tag, schoolId, after)
            return fetch(after)
        }

        override suspend fun createQuestion(details: QuestionDetails): Question {
            writes += details
            return create()
        }
    }

    @Before fun setUp() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test
    fun localSearchUsesTitleAndBodyAndAdvancesFromTheServerCursor() = runTest {
        fetch = { after -> if (after == null) QuestionPage(listOf(first), cursor) else QuestionPage(listOf(second)) }
        val model = model()
        assertTrue(model.state.value.loading)
        runCurrent()
        model.changeSearch("  PORTFOLIO ")
        assertTrue(model.state.value.visibleQuestions.isEmpty())
        model.loadMore()
        runCurrent()
        assertEquals(listOf(second), model.state.value.visibleQuestions)
        assertEquals(cursor, reads.last().third)
        model.changeSearch("radiONICA")
        assertEquals(listOf(first), model.state.value.visibleQuestions)
        model.changeSearch("")
        assertEquals(listOf(first, second), model.state.value.visibleQuestions)
    }

    @Test
    fun scopedFiltersResetPaginationAndErrorsCanBeRetried() = runTest {
        val model = model()
        runCurrent()
        assertFalse(model.state.value.loading)
        assertTrue(model.state.value.questions.isEmpty())
        fetch = { throw QuestionFailure(Reason.UNAVAILABLE) }
        model.selectSchool("school")
        model.changeTagInput("  UPIS ")
        model.applyTag()
        runCurrent()
        assertEquals(Triple("upis", "school", null), reads.last())
        assertEquals(R.string.activities_error_network, model.state.value.error)
        fetch = { QuestionPage(listOf(first, second.copy(status = ForumContentStatus.HIDDEN))) }
        model.retry()
        runCurrent()
        assertEquals(listOf(first), model.state.value.questions)
        model.resetFilters()
        runCurrent()
        assertEquals(Triple(null, null, null), reads.last())
    }

    @Test
    fun onlyActiveHighSchoolStudentsCanPublishAndAConfirmedWriteRefreshesTheFeed() = runTest {
        val otherRoles = UserRole.entries.filterNot { it == UserRole.HIGHSCHOOL_STUDENT }
        for (role in otherRoles) {
            val other = model(role)
            assertFalse(other.canPublish)
            other.editDraft { QuestionDraft("Valjan naslov", "Valjan tekst") }
            other.publish()
        }
        val banned = model(status = AccountStatus.BANNED)
        banned.publish()
        runCurrent()
        assertTrue(writes.isEmpty())

        val model = model()
        runCurrent()
        model.publish()
        assertNotNull(model.form.value.titleError)
        assertNotNull(model.form.value.bodyError)
        val pending = CompletableDeferred<Question>()
        create = { pending.await() }
        model.selectSchool("some-other-school")
        model.editDraft { QuestionDraft(" Koliko traje? ", " Zanima me trajanje. ", " UPIS, članstvo ", "school") }
        model.publish()
        model.publish()
        runCurrent()
        assertTrue(model.form.value.saving)
        assertEquals(QuestionDetails("Koliko traje?", "Zanima me trajanje.", listOf("upis", "članstvo"), "school"), writes.single())
        fetch = { QuestionPage(listOf(first)) }
        pending.complete(first)
        runCurrent()
        assertTrue(model.form.value.finished && model.state.value.published)
        assertEquals(Triple(null, null, null), reads.last())
        assertEquals(listOf(first), model.state.value.questions)
    }

    @Test
    fun uncertainPublicationBlocksBlindRetriesAndReloadsTheFeed() = runTest {
        val model = model()
        runCurrent()
        create = { throw QuestionFailure(Reason.PUBLICATION_UNCERTAIN) }
        model.editDraft { QuestionDraft("Naslov", "Tekst") }
        model.publish()
        runCurrent()
        assertTrue(model.form.value.uncertain)
        assertFalse(model.form.value.saving || model.state.value.published)
        model.publish()
        runCurrent()
        assertEquals(1, writes.size)
        assertEquals(2, reads.size)
    }

    private fun question(id: String, body: String) =
        Question(id, "author", "Pitanje $id", body, ForumContentStatus.PUBLISHED, now, now)

    private fun model(
        role: UserRole = UserRole.HIGHSCHOOL_STUDENT, status: AccountStatus = AccountStatus.ACTIVE
    ) = ForumViewModel(UserProfile("uid", "Učenik", "test@example.invalid", role, status, now), repo, FakeSchoolRepository())
}
