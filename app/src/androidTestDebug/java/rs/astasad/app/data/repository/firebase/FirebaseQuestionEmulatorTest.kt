package rs.astasad.app.data.repository.firebase

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rs.astasad.app.BuildConfig
import rs.astasad.app.FirebaseDevApplication
import rs.astasad.app.data.model.ForumContentStatus
import rs.astasad.app.data.repository.QuestionDetails
import rs.astasad.app.data.repository.QuestionFailure

@RunWith(AndroidJUnit4::class)
class FirebaseQuestionEmulatorTest {
    @Test
    fun seededRolesReadPublishedQuestionsAndOnlyHighSchoolCanPublish() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("forumEmulator") == "true")
        val password = checkNotNull(arguments.getString("forumSeedPassword")) { "Supply the local FB-05 seed password" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(BuildConfig.FIREBASE_FUNCTIONS_EMULATOR_ORIGIN.isNotEmpty())
        assertTrue(context.applicationContext is FirebaseDevApplication)
        assertEquals("a-sta-sad-dev", FirebaseApp.getInstance().options.projectId)

        val auth = FirebaseAuthRepository(context)
        val draft = QuestionDetails("Test pitanja o upisu", "Kako izgleda prijemni?", listOf("Upis"), "fb05-school-01")
        try {
            withTimeout(90_000) {
                for (uid in listOf("fb05-admin-01", "fb05-professor-01", "fb05-student-01", "fb05-highschool-01")) {
                    auth.signIn("$uid@example.invalid", password)
                    val repository = FirebaseQuestionRepository(context, uid)
                    val seeded = checkNotNull(repository.getQuestion("fb05-question-01"))
                    assertEquals(2, seeded.publishedAnswerCount)
                    try {
                        repository.getQuestion("missing-forum-integration-question")
                        throw AssertionError("Missing question IDs must be restricted")
                    } catch (failure: QuestionFailure) {
                        assertEquals(QuestionFailure.Reason.PERMISSION_DENIED, failure.reason)
                    }
                    val filtered = repository.listQuestions(tag = "  RADIONICE ", schoolId = "fb05-school-01")
                    assertTrue(filtered.any { it.id == seeded.id })
                    assertTrue(filtered.all { it.status == ForumContentStatus.PUBLISHED && it.schoolId == "fb05-school-01" })

                    if (uid == "fb05-highschool-01") {
                        val created = repository.createQuestion(draft)
                        assertEquals(uid, created.authorId)
                        assertEquals(listOf("upis"), created.tags)
                        assertEquals(0, created.publishedAnswerCount)
                        assertEquals(created.createdAt, created.updatedAt)
                        assertTrue(repository.listQuestions(tag = "upis").any { it.id == created.id })
                    } else {
                        try {
                            repository.createQuestion(draft)
                            throw AssertionError("Only a high-school student may publish")
                        } catch (failure: QuestionFailure) {
                            assertEquals(QuestionFailure.Reason.PERMISSION_DENIED, failure.reason)
                        }
                    }
                }
            }
        } finally {
            auth.signOut()
        }
    }
}
