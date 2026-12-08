package rs.astasad.app.features.activities

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rs.astasad.app.BuildConfig
import rs.astasad.app.FirebaseDevApplication
import rs.astasad.app.MainActivity
import rs.astasad.app.R
import rs.astasad.app.data.repository.firebase.FirebaseAuthRepository

@RunWith(AndroidJUnit4::class)
class ActivityFeedEmulatorTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun fourSeededRolesCanOpenAndScrollThePublishedFeed() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("act01FeedEmulator") == "true")
        val password = checkNotNull(arguments.getString("act01SeedPassword")) { "Supply the local FB-05 seed password" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(!BuildConfig.FIREBASE_CLOUD)
        assertTrue(context.applicationContext is FirebaseDevApplication)
        assertEquals("a-sta-sad-dev", FirebaseApp.getInstance().options.projectId)
        val auth = FirebaseAuthRepository(context)
        val roles = listOf(
            "fb05-admin-01" to R.string.admin_dashboard_title,
            "fb05-professor-01" to R.string.professor_dashboard_title,
            "fb05-student-01" to R.string.student_dashboard_title,
            "fb05-highschool-01" to R.string.high_school_dashboard_title
        )

        try {
            runBlocking { auth.signOut() }
            for ((uid, dashboard) in roles) {
                waitFor(context.getString(R.string.auth_sign_in))
                runBlocking { withTimeout(15_000) { auth.signIn("$uid@example.invalid", password) } }
                waitFor(context.getString(dashboard))
                compose.onNodeWithText(context.getString(R.string.nav_activities)).performClick()
                waitFor("Od ideje do prototipa")
                compose.onNodeWithText("Akademija Svetionik").assertIsDisplayed()
                compose.onNodeWithText("3. 11. 2026. u 10:00 – 12:00").assertIsDisplayed()
                compose.onNode(hasSetTextAction()).performTextInput("  pRoToTiPa ")
                waitFor(context.getString(R.string.activities_match_count, 1))
                compose.onNode(hasScrollAction()).performScrollToNode(hasText("Od ideje do prototipa"))
                compose.onNodeWithText("Od ideje do prototipa").performClick()
                waitFor(context.getString(R.string.activity_detail_title))
                waitFor("Od ideje do prototipa. Program obuhvata praktičan primer i razgovor sa mentorima.")
                compose.onNode(hasScrollAction()).performScrollToNode(hasText(context.getString(R.string.activity_detail_reserved)))
                compose.onNodeWithText(context.getString(R.string.activity_detail_reserved)).assertIsDisplayed()
                val edit = compose.onNodeWithText(context.getString(R.string.activity_detail_edit))
                if (uid in setOf("fb05-admin-01", "fb05-professor-01")) edit.assertExists() else edit.assertDoesNotExist()
                compose.onNodeWithContentDescription(context.getString(R.string.nav_back)).performClick()
                compose.onNode(hasScrollAction()).performScrollToNode(hasText(context.getString(R.string.activities_reset_filters)))
                waitFor(context.getString(R.string.activities_match_count, 1))
                compose.onNodeWithText(context.getString(R.string.activities_reset_filters)).performClick()
                waitFor(context.getString(R.string.activities_match_count, 10))
                val finalTitle = "Prvi koraci u programiranju"
                compose.onNode(hasScrollAction()).performScrollToNode(hasText(finalTitle))
                compose.onNodeWithText(finalTitle).assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.nav_profile)).performClick()
                compose.onNodeWithText(context.getString(R.string.auth_sign_out)).performClick()
            }
            waitFor(context.getString(R.string.auth_sign_in))
        } finally {
            runBlocking { auth.signOut() }
        }
    }

    private fun waitFor(label: String) {
        compose.waitUntil(25_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }
}
