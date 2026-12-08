package rs.astasad.app.data.repository.firebase

import com.google.firebase.Timestamp
import rs.astasad.app.data.model.Program
import rs.astasad.app.data.model.School
import rs.astasad.app.data.repository.CatalogFailure
import rs.astasad.app.data.repository.CatalogFailure.Reason

internal fun decodeSchool(id: String, data: Map<String, Any?>): School {
    val document = CatalogDocument(id, data)
    val (createdAt, updatedAt) = document.timestamps()
    return School(
        id = id,
        name = document.requiredText("name"),
        city = document.requiredText("city"),
        description = document.requiredText("description"),
        website = document.optionalText("website"),
        createdAt = createdAt.toInstant(),
        updatedAt = updatedAt.toInstant(),
        archivedAt = document.archivedAt(createdAt, updatedAt)?.toInstant()
    )
}

internal fun decodeProgram(id: String, data: Map<String, Any?>): Program {
    val document = CatalogDocument(id, data)
    val (createdAt, updatedAt) = document.timestamps()
    val schoolId = document.requiredText("schoolId")
    if (!validCatalogId(schoolId)) throw CatalogFailure(Reason.MALFORMED_DOCUMENT, id)
    return Program(
        id = id,
        schoolId = schoolId,
        title = document.requiredText("title"),
        description = document.requiredText("description"),
        createdAt = createdAt.toInstant(),
        updatedAt = updatedAt.toInstant(),
        archivedAt = document.archivedAt(createdAt, updatedAt)?.toInstant()
    )
}

private class CatalogDocument(private val id: String, private val data: Map<String, Any?>) {
    fun requiredText(field: String): String =
        (data[field] as? String)?.takeIf { it.isNotEmpty() } ?: malformed()

    fun optionalText(field: String): String? {
        val value = data[field] ?: return null
        return value as? String ?: malformed()
    }

    fun timestamps(): Pair<Timestamp, Timestamp> {
        val createdAt = data["createdAt"] as? Timestamp ?: malformed()
        val updatedAt = data["updatedAt"] as? Timestamp ?: malformed()
        if (updatedAt < createdAt) malformed()
        return createdAt to updatedAt
    }

    fun archivedAt(createdAt: Timestamp, updatedAt: Timestamp): Timestamp? {
        if (!data.containsKey("archivedAt") && !data.containsKey("archivedFromUpdatedAt")) return null
        val archive = data["archivedAt"] as? Timestamp ?: malformed()
        val previous = data["archivedFromUpdatedAt"] as? Timestamp ?: malformed()
        if (archive != updatedAt || previous < createdAt || previous >= archive) malformed()
        return archive
    }

    private fun malformed(): Nothing = throw CatalogFailure(Reason.MALFORMED_DOCUMENT, id)
}

internal fun catalogArchiveReceiptMatches(data: Map<String, Any?>, revision: Timestamp): Boolean =
    data["archivedFromUpdatedAt"] == revision && data["archivedAt"] is Timestamp &&
        data["archivedAt"] == data["updatedAt"]

internal fun validCatalogId(id: String): Boolean =
    id.isNotEmpty() && id == id.trim() && '/' !in id && id != "." && id != ".." &&
        id.none { it <= '\u001f' || it == '\u007f' } && id.toByteArray().size <= 1500 &&
        !(id.length >= 4 && id.startsWith("__") && id.endsWith("__"))

internal fun requireCatalogId(id: String) {
    if (!validCatalogId(id)) throw CatalogFailure(Reason.INVALID_INPUT)
}

internal fun requireCatalogText(vararg values: String) {
    if (values.any { it.isBlank() }) throw CatalogFailure(Reason.INVALID_INPUT)
}
