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

internal class LocalCallableFailure(
    val status: String,
    val httpStatus: Int = 0,
    val serverMessage: String? = null,
    val details: String? = null
) : Exception(status)

internal suspend fun callLocalFunction(
    app: FirebaseApp, function: String, data: JSONObject, expectedUid: String? = null
): JSONObject {
    val origin = BuildConfig.FIREBASE_FUNCTIONS_EMULATOR_ORIGIN
    if (!hasConfiguredLocalFunctions()) throw LocalCallableFailure("NO_ORIGIN")
    val project = app.options.projectId ?: throw LocalCallableFailure("NO_PROJECT")
    val user = FirebaseAuth.getInstance(app).currentUser ?: throw LocalCallableFailure("UNAUTHENTICATED")
    if (expectedUid != null && expectedUid != user.uid) throw LocalCallableFailure("UNAUTHENTICATED")
    val token = try {
        user.getIdToken(false).await().token ?: throw LocalCallableFailure("UNAUTHENTICATED")
    } catch (_: FirebaseNetworkException) {
        throw LocalCallableFailure("UNAVAILABLE")
    } catch (_: FirebaseAuthInvalidUserException) {
        throw LocalCallableFailure("UNAUTHENTICATED")
    } catch (_: FirebaseAuthException) {
        throw LocalCallableFailure("INTERNAL")
    }

    val endpoint = URI.create("$origin/$project/us-central1/$function")
    return withContext(Dispatchers.IO) {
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
                val body = JSONObject().put("data", data).toString().toByteArray()
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }

                val status = connection.responseCode
                val stream = if (status == HttpURLConnection.HTTP_OK) connection.inputStream else connection.errorStream
                val response = parseCallableBody(stream?.bufferedReader()?.use { it.readText() })
                if (status == HttpURLConnection.HTTP_OK) {
                    response?.optJSONObject("result")?.let { return@withContext it }
                }
                val error = response?.optJSONObject("error")
                throw LocalCallableFailure(
                    error?.optString("status").orEmpty(), status,
                    error?.optString("message"), error?.optString("details")
                )
            } finally {
                connection.disconnect()
            }
        } catch (_: IOException) {
            throw LocalCallableFailure("UNAVAILABLE")
        }
    }
}

private fun parseCallableBody(text: String?): JSONObject? = try {
    text?.let(::JSONObject)
} catch (_: JSONException) {
    null
}

internal fun hasConfiguredLocalFunctions(): Boolean =
    BuildConfig.DEBUG && BuildConfig.FIREBASE_FUNCTIONS_EMULATOR_ORIGIN.isNotEmpty()
