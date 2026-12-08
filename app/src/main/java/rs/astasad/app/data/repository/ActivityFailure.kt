package rs.astasad.app.data.repository

class ActivityFailure(
    val reason: Reason,
    val documentId: String? = null
) : Exception(reason.name) {
    enum class Reason {
        CONFIGURATION_UNAVAILABLE,
        UNAUTHENTICATED,
        PERMISSION_DENIED,
        NOT_FOUND,
        INVALID_INPUT,
        MALFORMED_DOCUMENT,
        INVALID_STATUS_TRANSITION,
        CAPACITY_BELOW_RESERVATIONS,
        STALE_ACTIVITY,
        INVALID_SCHEDULE,
        OVERLAPPING_SLOTS,
        UNAVAILABLE,
        /** Creation was confirmed. Reload using documentId. */
        CREATED_RESULT_UNAVAILABLE,
        UNEXPECTED
    }
}
