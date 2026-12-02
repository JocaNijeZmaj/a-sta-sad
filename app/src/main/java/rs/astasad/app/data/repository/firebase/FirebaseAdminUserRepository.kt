package rs.astasad.app.data.repository.firebase

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import rs.astasad.app.BuildConfig
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.AdminUserAction
import rs.astasad.app.data.repository.AdminUserFailure
import rs.astasad.app.data.repository.AdminUserFailure.Reason
import rs.astasad.app.data.repository.AdminUserPage
import rs.astasad.app.data.repository.AdminUserRepository
import rs.astasad.app.data.repository.AuthFailure
import rs.astasad.app.data.repository.ManagedUser
import rs.astasad.app.data.repository.ManagedUserEdit
import rs.astasad.app.data.repository.ProfileObservation

internal class FirebaseAdminUserRepository(context: Context) : AdminUserRepository {
    private val applicationContext = context.applicationContext
    private val auth = FirebaseAuthRepository(applicationContext)

    private fun app(): FirebaseApp {
        if (!isAvailable) throw AdminUserFailure(Reason.CONFIGURATION)
        return FirebaseApp.initializeApp(applicationContext) ?: throw AdminUserFailure(Reason.CONFIGURATION)
    }

    private val users get() = FirebaseFirestore.getInstance(app()).collection("users")

    override suspend fun listPage(afterUid: String?): AdminUserPage = operation {
        val query = users.orderBy(FieldPath.documentId()).limit(PAGE_SIZE + 1)
        val documents = (if (afterUid == null) query else query.startAfter(afterUid)).get(Source.SERVER).await().documents
        val page = documents.take(PAGE_SIZE.toInt())
        val profiles = page.mapNotNull { document ->
            (decodeSessionProfile(document.id, document.data) as? ProfileObservation.Verified)?.profile
        }
        AdminUserPage(profiles, page.lastOrNull()?.id?.takeIf { documents.size > PAGE_SIZE }, page.size - profiles.size)
    }

    override suspend fun getUser(uid: String): ManagedUser? = operation {
        checkId(uid)
        val document = users.document(uid).get(Source.SERVER).await()
        if (!document.exists()) return@operation null
        val profile = (decodeSessionProfile(uid, document.data) as? ProfileObservation.Verified)?.profile
            ?: throw AdminUserFailure(Reason.MALFORMED)
        val revision = document.getTimestamp("updatedAt")?.toInstant() ?: throw AdminUserFailure(Reason.MALFORMED)
        val state = callLocalFunction(app(), "getManagedAccountState", JSONObject().put("uid", uid))
        if (state.optString("uid") != uid || !state.has("canSignIn")) throw AdminUserFailure(Reason.UNEXPECTED)
        val lifecycle = state.optString("lifecycle")
        ManagedUser(profile, revision, lifecycle == "REMOVED", lifecycle == "PROVISIONING", state.optBoolean("canSignIn"))
    }

    override suspend fun create(email: String, displayName: String, role: UserRole, schoolId: String?): String = operation {
        val data = JSONObject().put("email", email).put("displayName", displayName).put("role", role.name)
            .put("schoolId", schoolId ?: JSONObject.NULL)
        callLocalFunction(app(), "createPrivilegedAccount", data).optString("uid").also(::checkId)
    }

    override suspend fun update(user: ManagedUser, edit: ManagedUserEdit) {
        val data = user.request().put("displayName", edit.displayName).put("phone", edit.phone ?: JSONObject.NULL)
            .put("role", edit.role.name).put("schoolId", edit.schoolId ?: JSONObject.NULL)
        mutate("updateManagedIdentity", user.profile.id, data)
    }

    override suspend fun changeStatus(user: ManagedUser, action: AdminUserAction) {
        mutate("changeManagedAccountStatus", user.profile.id, user.request().put("action", action.name))
    }

    override suspend fun sendOnboarding(user: ManagedUser) {
        app()
        try {
            auth.sendPasswordReset(user.profile.email)
        } catch (failure: AuthFailure) {
            throw AdminUserFailure(if (failure.reason == AuthFailure.Reason.NETWORK) Reason.NETWORK else Reason.UNEXPECTED)
        }
    }

    private suspend fun mutate(function: String, uid: String, data: JSONObject) = operation {
        if (callLocalFunction(app(), function, data).optString("uid") != uid) throw AdminUserFailure(Reason.UNEXPECTED)
    }

    private fun ManagedUser.request() = JSONObject().put("uid", profile.id).put(
        "revision", JSONObject().put("seconds", revision.epochSecond).put("nanoseconds", revision.nano)
    )

    private fun checkId(uid: String) {
        if (!validCatalogId(uid)) throw AdminUserFailure(Reason.INVALID)
    }

    private suspend fun <T> operation(block: suspend () -> T): T = try {
        block()
    } catch (failure: LocalCallableFailure) {
        throw AdminUserFailure(adminUserFailureReason(failure.status, failure.details, failure.httpStatus))
    } catch (failure: FirebaseFirestoreException) {
        throw AdminUserFailure(adminUserFailureReason(failure.code.name, null, 0))
    }

    companion object {
        private const val PAGE_SIZE = 25L
        val isAvailable get() = BuildConfig.CATALOG_DELETE_ORIGIN.isNotEmpty()
    }
}

internal fun adminUserFailureReason(status: String, details: String?, httpStatus: Int): Reason = when (details) {
    "STALE_PROFILE" -> Reason.STALE
    "PROGRAM_SCHOOL" -> Reason.PROGRAM_SCHOOL
    "DEACTIVATED" -> Reason.DEACTIVATED
    "PROVISIONING" -> Reason.PROVISIONING
    "AUTH_DISABLED" -> Reason.AUTH_DISABLED
    "AUTH_DISABLE_PENDING" -> Reason.AUTH_DISABLE_PENDING
    else -> when (status) {
        "NO_PROJECT", "NO_ORIGIN" -> Reason.CONFIGURATION
        "UNAUTHENTICATED", "PERMISSION_DENIED" -> Reason.ACCESS
        "NOT_FOUND" -> Reason.MISSING
        "INVALID_ARGUMENT" -> Reason.INVALID
        "ALREADY_EXISTS" -> Reason.DUPLICATE
        "UNAVAILABLE", "DEADLINE_EXCEEDED", "ABORTED", "RESOURCE_EXHAUSTED" -> Reason.NETWORK
        else -> when (httpStatus) {
            401, 403 -> Reason.ACCESS
            404 -> Reason.CONFIGURATION
            429, 502, 503, 504 -> Reason.NETWORK
            else -> Reason.UNEXPECTED
        }
    }
}
