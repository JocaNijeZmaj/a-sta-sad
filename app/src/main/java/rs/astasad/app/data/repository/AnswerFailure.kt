package rs.astasad.app.data.repository

class AnswerFailure(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        UNAVAILABLE, WRITE_UNAVAILABLE, PERMISSION_DENIED, INVALID_INPUT, INVALID_DATA,
        NOT_FOUND, CONFLICT, WRITE_UNCERTAIN, PUBLISHED_RESULT_UNAVAILABLE, UNSUPPORTED, UNEXPECTED
    }
}
