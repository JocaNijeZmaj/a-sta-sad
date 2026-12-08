package rs.astasad.app.data.repository

class EnrollmentFailure(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        UNAVAILABLE, ACCESS, MISSING, INVALID_INPUT, INVALID_DATA, ALREADY_ENROLLED,
        FULL, INELIGIBLE_PARTICIPANT, CLOSED, NOT_ENDED, CONFLICT, NETWORK, OUTCOME_UNKNOWN, UNEXPECTED
    }
}
