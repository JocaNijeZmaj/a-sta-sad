package rs.astasad.app.data.repository.firebase

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rs.astasad.app.FirebaseDevApplication
import rs.astasad.app.data.repository.AnswerFailure
import rs.astasad.app.data.repository.AnswerSort

@RunWith(AndroidJUnit4::class)
class FirebaseAnswerEmulatorTest {
    @Test
    fun seededReadersAndAuthorizedWritersCanUseTheSameThread() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("forumEmulator") == "true")
        val password = checkNotNull(arguments.getString("forumSeedPassword")) { "Supply the local FB-05 seed password" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.applicationContext is FirebaseDevApplication)
        assertEquals("a-sta-sad-dev", FirebaseApp.getInstance().options.projectId)

        val auth = FirebaseAuthRepository(context)
        val questionId = "fb05-question-01"
        try {
            withTimeout(90_000) {
                for (role in listOf("admin", "highschool", "student", "professor")) {
                    val uid = "fb05-$role-01"
                    auth.signIn("$uid@example.invalid", password)
                    val questions = FirebaseQuestionRepository(context, uid)
                    val repository = FirebaseAnswerRepository(context, uid)
                    val question = checkNotNull(questions.getQuestion(questionId))
                    assertEquals(question.acceptedAnswerId, repository.listAnswers(questionId, AnswerSort.MOST_HELPFUL).first().id)
                    assertNull(repository.getAnswer(questionId, "missing-answer"))
                    if (role in listOf("admin", "highschool")) {
                        try {
                            repository.createAnswer(questionId, "Nedozvoljen pokušaj.")
                            throw AssertionError("Expected answer publication denial")
                        } catch (failure: AnswerFailure) {
                            assertEquals(AnswerFailure.Reason.PERMISSION_DENIED, failure.reason)
                        }
                    } else {
                        val id = UUID.randomUUID().toString()
                        val created = coroutineScope {
                            val first = async { repository.createAnswer(questionId, "Odgovor sa emulatora.", id) }
                            val second = async { repository.createAnswer(questionId, "Odgovor sa emulatora.", id) }
                            first.await().also { assertEquals(it, second.await()) }
                        }
                        assertEquals(uid, created.authorId)
                        assertEquals(question.publishedAnswerCount + 1, questions.getQuestion(questionId)?.publishedAnswerCount)
                        assertTrue(repository.listAnswers(questionId).any { it.id == created.id })
                        repository.updateOwnAnswer(created.id, "Izmenjen odgovor.", created.updatedAt)
                        val edited = checkNotNull(repository.getAnswer(questionId, created.id))
                        assertEquals("Izmenjen odgovor.", edited.body)
                        assertEquals(question.publishedAnswerCount + 1, questions.getQuestion(questionId)?.publishedAnswerCount)
                        try {
                            repository.updateOwnAnswer(edited.id, "Zastareo odgovor.", created.updatedAt)
                            throw AssertionError("Expected stale edit rejection")
                        } catch (failure: AnswerFailure) {
                            assertEquals(AnswerFailure.Reason.CONFLICT, failure.reason)
                        }
                        repository.deleteOwnAnswer(edited.id, edited.updatedAt)
                        repository.deleteOwnAnswer(edited.id, edited.updatedAt)
                        assertNull(repository.getAnswer(questionId, edited.id))
                        assertEquals(question.publishedAnswerCount, questions.getQuestion(questionId)?.publishedAnswerCount)
                    }
                }
            }
        } finally {
            auth.signOut()
        }
    }
}
