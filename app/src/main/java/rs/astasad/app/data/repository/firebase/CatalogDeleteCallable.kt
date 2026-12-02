package rs.astasad.app.data.repository.firebase

import com.google.firebase.FirebaseApp
import org.json.JSONObject
import rs.astasad.app.BuildConfig
import rs.astasad.app.data.repository.CatalogFailure
import rs.astasad.app.data.repository.CatalogFailure.Reason

internal suspend fun deleteCatalogEntry(collection: String, id: String, getApp: () -> FirebaseApp) {
    if (BuildConfig.CATALOG_DELETE_ORIGIN.isEmpty()) throw CatalogFailure(Reason.DELETE_UNAVAILABLE, id)
    try {
        val data = JSONObject().put("collection", collection).put("id", id)
        val result = callLocalFunction(getApp(), "deleteCatalogEntry", data)
        if (result.optString("id") != id) throw CatalogFailure(Reason.UNEXPECTED, id)
    } catch (failure: LocalCallableFailure) {
        val reason = when (failure.status) {
            "NO_PROJECT" -> Reason.CONFIGURATION_UNAVAILABLE
            "NO_ORIGIN" -> Reason.DELETE_UNAVAILABLE
            else -> callableDeleteFailureReason(failure.httpStatus, failure.status, failure.serverMessage)
        }
        throw CatalogFailure(reason, id)
    }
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
