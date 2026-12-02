package rs.astasad.app.data.repository

class CatalogFailure(
    val reason: Reason,
    val documentId: String? = null
) : Exception(reason.name) {
    enum class Reason {
        CONFIGURATION_UNAVAILABLE,
        UNAUTHENTICATED,
        PERMISSION_DENIED,
        NOT_FOUND,
        INVALID_INPUT,
        INVALID_SCHOOL_REFERENCE,
        MALFORMED_DOCUMENT,
        REFERENCED,
        UNAVAILABLE,
        DELETE_UNAVAILABLE,
        /** Creation was confirmed. Use documentId to reload the row. */
        CREATED_RESULT_UNAVAILABLE,
        UNEXPECTED
    }
}
