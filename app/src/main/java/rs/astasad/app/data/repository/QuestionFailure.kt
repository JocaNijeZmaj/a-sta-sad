package rs.astasad.app.data.repository

class QuestionFailure(val reason: Reason, val questionId: String? = null) : Exception(reason.name) {
    enum class Reason {
        CONFIGURATION_UNAVAILABLE, PERMISSION_DENIED, UNAVAILABLE, INVALID_INPUT, MALFORMED_DOCUMENT,
        PUBLICATION_UNCERTAIN, CREATED_RESULT_UNAVAILABLE, UNSUPPORTED, UNEXPECTED
    }
}
