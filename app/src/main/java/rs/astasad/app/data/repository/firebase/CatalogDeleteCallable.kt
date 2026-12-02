package rs.astasad.app.data.repository.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import rs.astasad.app.BuildConfig
import rs.astasad.app.data.repository.CatalogFailure
import rs.astasad.app.data.repository.CatalogFailure.Reason

internal suspend fun deleteCatalogEntry(collection: String, id: String, getApp: () -> FirebaseApp) {
    val origin = BuildConfig.CATALOG_DELETE_ORIGIN
    if (origin.isEmpty()) throw CatalogFailure(Reason.DELETE_UNAVAILABLE, id)

    val app = getApp()
    val projectId = app.options.projectId ?: throw CatalogFailure(Reason.CONFIGURATION_UNAVAILABLE, id)
    val user = FirebaseAuth.getInstance(app).currentUser ?: throw CatalogFailure(Reason.UNAUTHENTICATED, id)
    val token = try {
        user.getIdToken(false).await().token ?: throw CatalogFailure(Reason.UNAUTHENTICATED, id)
    } catch (_: FirebaseNetworkException) {
        throw CatalogFailure(Reason.UNAVAILABLE, id)
    } catch (_: FirebaseAuthInvalidUserException) {
        throw CatalogFailure(Reason.UNAUTHENTICATED, id)
    } catch (_: FirebaseAuthException) {
        throw CatalogFailure(Reason.UNEXPECTED, id)
    }

    // The callable verifies the Firebase ID token and derives the caller UID itself.
    val endpoint = URI.create("$origin/$projectId/us-central1/deleteCatalogEntry")
    withContext(Dispatchers.IO) {
        try {
            val connection = endpoint.toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 15_000
                connection.requestMethod = "POST"
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.doOutput = true
                val data = JSONObject().put("collection", collection).put("id", id)
                val body = JSONObject().put("data", data).toString().toByteArray()
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }

                val status = connection.responseCode
                val stream = if (status == HttpURLConnection.HTTP_OK) connection.inputStream else connection.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() }
                val response = parseCallableBody(text)
                if (status == HttpURLConnection.HTTP_OK && response?.optJSONObject("result")?.optString("id") == id) {
                    return@withContext
                }
                val error = response?.optJSONObject("error")
                val reason = callableDeleteFailureReason(status, error?.optString("status"), error?.optString("message"))
                throw CatalogFailure(reason, id)
            } finally {
                connection.disconnect()
            }
        } catch (_: IOException) {
            throw CatalogFailure(Reason.UNAVAILABLE, id)
        }
    }
}

private fun parseCallableBody(text: String?): JSONObject? = try {
    text?.let(::JSONObject)
} catch (_: JSONException) {
    null
}

internal fun callableDeleteFailureReason(httpStatus: Int, status: String?, message: String?): Reason =
    when (status) {
        "PERMISSION_DENIED" -> Reason.PERMISSION_DENIED
        "UNAUTHENTICATED" -> Reason.UNAUTHENTICATED
        "NOT_FOUND" -> Reason.NOT_FOUND
        "INVALID_ARGUMENT" -> Reason.INVALID_INPUT
        "FAILED_PRECONDITION" -> if (message == "The catalog entry is still referenced.") Reason.REFERENCED else Reason.DELETE_UNAVAILABLE
        "UNAVAILABLE", "DEADLINE_EXCEEDED", "RESOURCE_EXHAUSTED", "ABORTED" -> Reason.UNAVAILABLE
        else -> when (httpStatus) {
            401 -> Reason.UNAUTHENTICATED
            403 -> Reason.PERMISSION_DENIED
            404 -> Reason.DELETE_UNAVAILABLE
            429, 502, 503, 504 -> Reason.UNAVAILABLE
            else -> Reason.UNEXPECTED
        }
    }
