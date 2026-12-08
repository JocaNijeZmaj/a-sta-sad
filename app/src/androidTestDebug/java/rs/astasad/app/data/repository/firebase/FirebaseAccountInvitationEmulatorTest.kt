package rs.astasad.app.data.repository.firebase

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rs.astasad.app.FirebaseDevApplication
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.AdminUserAction
import rs.astasad.app.data.repository.InvitationFailure

@RunWith(AndroidJUnit4::class)
class FirebaseAccountInvitationEmulatorTest {
    @Test
    fun invitedAccountVerifiesAndLosesApplicationAccessWithoutDisablingAuth() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("spark11") == "true")
        val adminPassword = requireNotNull(args.getString("spark11Password"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.applicationContext is FirebaseDevApplication)
        val app = FirebaseApp.getInstance()
        assertEquals("a-sta-sad-dev", app.options.projectId)
        val sdk = FirebaseAuth.getInstance(app)
        val auth = FirebaseAuthRepository(context)
        val admins = FirebaseAdminUserRepository(context)
        val onboarding = FirebaseAccountInvitationRepository(context)
        val email = "invite-${UUID.randomUUID()}@example.invalid"
        val password = UUID.randomUUID().toString()
        try {
            withTimeout(90_000) {
                auth.signIn("fb05-admin-01@example.invalid", adminPassword)
                val adminUid = sdk.currentUser?.uid
                val invite = admins.invite(email, "Pozvani profesor", UserRole.PROFESSOR, "fb05-school-02")
                assertEquals(adminUid, sdk.currentUser?.uid)
                auth.signOut()
                onboarding.register(email, password)
                val uid = requireNotNull(sdk.currentUser?.uid)
                try {
                    onboarding.redeem(uid, invite.code)
                    error("Expected email verification before redemption")
                } catch (failure: InvitationFailure) {
                    assertEquals(InvitationFailure.Reason.VERIFY_EMAIL, failure.reason)
                }
                onboarding.sendVerification(uid)
                sdk.applyActionCode(verificationCode(email)).await()
                onboarding.redeem(uid, invite.code)
                val db = FirebaseFirestore.getInstance(app)
                val own = db.collection("users").document(uid).get(Source.SERVER).await()
                assertEquals(UserRole.PROFESSOR.name, own.getString("role"))
                assertEquals("fb05-school-02", own.getString("schoolId"))

                auth.signOut()
                auth.signIn("fb05-admin-01@example.invalid", adminPassword)
                val active = requireNotNull(admins.getUser(uid))
                admins.changeStatus(active, AdminUserAction.BAN)
                val banned = requireNotNull(admins.getUser(uid))
                assertEquals(AccountStatus.BANNED, banned.profile.status)
                admins.changeStatus(banned, AdminUserAction.REACTIVATE)
                val reactivated = requireNotNull(admins.getUser(uid))
                assertEquals(AccountStatus.ACTIVE, reactivated.profile.status)
                admins.changeStatus(reactivated, AdminUserAction.DEACTIVATE)
                assertTrue(requireNotNull(admins.getUser(uid)).deactivated)
                auth.signOut()
                auth.signIn(email, password)
                assertEquals(uid, sdk.currentUser?.uid)
                assertEquals("BANNED", db.collection("users").document(uid).get(Source.SERVER).await().getString("status"))
            }
        } finally {
            auth.signOut()
        }
    }

    private suspend fun verificationCode(email: String): String = withContext(Dispatchers.IO) {
        val connection = URL("http://10.0.2.2:9099/emulator/v1/projects/a-sta-sad-dev/oobCodes")
            .openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        try {
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val codes = JSONObject(body).getJSONArray("oobCodes")
            (0 until codes.length()).map { codes.getJSONObject(it) }
                .last { it.optString("email") == email && it.optString("requestType") == "VERIFY_EMAIL" }
                .getString("oobCode")
        } finally {
            connection.disconnect()
        }
    }
}
