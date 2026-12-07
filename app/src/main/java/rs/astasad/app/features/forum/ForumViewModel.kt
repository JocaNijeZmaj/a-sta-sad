package rs.astasad.app.features.forum

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import rs.astasad.app.R
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.ForumContentStatus
import rs.astasad.app.data.model.Question
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.QUESTION_BODY_MAX
import rs.astasad.app.data.repository.QUESTION_TAG_COUNT
import rs.astasad.app.data.repository.QUESTION_TITLE_MAX
import rs.astasad.app.data.repository.QuestionCursor
import rs.astasad.app.data.repository.QuestionDetails
import rs.astasad.app.data.repository.QuestionFailure
import rs.astasad.app.data.repository.QuestionFailure.Reason
import rs.astasad.app.data.repository.QuestionRepository
import rs.astasad.app.data.repository.SchoolRepository
import rs.astasad.app.data.repository.isQuestionTag
import rs.astasad.app.data.repository.matchesQuestionSearch
import rs.astasad.app.data.repository.normalizedQuestionTag

internal data class ForumState(
    val schoolNames: Map<String, String> = emptyMap(),
    val loadingSchools: Boolean = false,
    val schoolsFailed: Boolean = false,
    val schoolFilter: String? = null,
    val tagInput: String = "",
    val tagFilter: String? = null,
    val tagError: Int? = null,
    val search: String = "",
    val questions: List<Question> = emptyList(),
    val next: QuestionCursor? = null,
    val loading: Boolean = true,
    val error: Int? = null,
    val published: Boolean = false
) {
    val visibleQuestions get() = questions.filter { it.matchesQuestionSearch(search.trim()) }
}

internal data class QuestionDraft(
    val title: String = "",
    val body: String = "",
    val tags: String = "",
    val schoolId: String? = null
)

internal data class QuestionFormState(
    val draft: QuestionDraft = QuestionDraft(),
    val titleError: Int? = null,
    val bodyError: Int? = null,
    val tagsError: Int? = null,
    val error: Int? = null,
    val saving: Boolean = false,
    val uncertain: Boolean = false,
    val finished: Boolean = false
)

internal class ForumViewModel(
    val viewer: UserProfile,
    private val questions: QuestionRepository,
    private val schools: SchoolRepository
) : ViewModel() {
    val canPublish = viewer.role == UserRole.HIGHSCHOOL_STUDENT && viewer.status == AccountStatus.ACTIVE
    private val _state = MutableStateFlow(ForumState())
    val state = _state.asStateFlow()
    private val _form = MutableStateFlow(QuestionFormState())
    val form = _form.asStateFlow()
    private var feedRequest: Job? = null

    init {
        reload()
        loadSchools()
    }

    fun changeSearch(search: String) { _state.update { it.copy(search = search) } }

    fun changeTagInput(tag: String) { _state.update { it.copy(tagInput = tag, tagError = null) } }

    fun applyTag() {
        val value = _state.value.tagInput.normalizedQuestionTag().takeIf(String::isNotEmpty)
        if (value != null && !value.isQuestionTag()) {
            _state.update { it.copy(tagError = R.string.forum_invalid_tags) }
            return
        }
        if (_state.value.tagFilter != value) {
            _state.update { it.copy(tagFilter = value, tagInput = value.orEmpty()) }
            reload()
        }
    }

    fun selectSchool(id: String?) {
        if (_state.value.schoolFilter == id) return
        _state.update { it.copy(schoolFilter = id) }
        reload()
    }

    fun resetFilters() {
        _state.update { it.copy(search = "", tagInput = "", tagFilter = null, schoolFilter = null, tagError = null) }
        reload()
    }

    fun retry() {
        if (feedRequest?.isActive != true) fetch(_state.value.next)
    }

    fun loadMore() {
        if (feedRequest?.isActive != true) _state.value.next?.let(::fetch)
    }

    private fun reload() {
        feedRequest?.cancel()
        _state.update { it.copy(questions = emptyList(), next = null, loading = true, error = null) }
        fetch(null)
    }

    private fun fetch(after: QuestionCursor?) {
        val filters = _state.value
        _state.update { it.copy(loading = true, error = null) }
        feedRequest = viewModelScope.launch {
            try {
                val page = questions.listQuestionPage(filters.tagFilter, filters.schoolFilter, after)
                val visible = page.questions.filter { it.status == ForumContentStatus.PUBLISHED }
                val names = coroutineScope {
                    visible.mapNotNull { it.schoolId }.distinct().filterNot { it in _state.value.schoolNames }
                        .associateWith { id -> async { catalogRequest { schools.getSchool(id)?.name } } }
                        .mapNotNull { (id, result) -> result.await()?.let { id to it } }
                        .toMap()
                }
                _state.update {
                    it.copy(
                        questions = ((if (after == null) emptyList() else it.questions) + visible).distinctBy(Question::id),
                        next = page.nextCursor, loading = false, schoolNames = it.schoolNames + names
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _state.update { it.copy(loading = false, error = failure.forumError()) }
            }
        }
    }

    fun loadSchools() {
        if (_state.value.loadingSchools) return
        _state.update { it.copy(loadingSchools = true, schoolsFailed = false) }
        viewModelScope.launch {
            val catalog = catalogRequest { schools.listSchools() }
            _state.update {
                it.copy(
                    schoolNames = it.schoolNames + catalog.orEmpty().associate { school -> school.id to school.name },
                    loadingSchools = false, schoolsFailed = catalog == null
                )
            }
        }
    }

    fun updateQuestion(question: Question) {
        _state.update { current ->
            current.copy(questions = current.questions.map { if (it.id == question.id) question else it })
        }
    }

    fun beginQuestion() {
        if (!canPublish || _form.value.saving) return
        _form.value = QuestionFormState()
        _state.update { it.copy(published = false) }
    }

    fun editDraft(change: (QuestionDraft) -> QuestionDraft) {
        _form.update {
            if (it.saving || it.finished || it.uncertain) it
            else QuestionFormState(draft = change(it.draft))
        }
    }

    fun publish() {
        val current = _form.value
        if (!canPublish || current.saving || current.finished || current.uncertain) return
        val draft = current.draft
        val title = draft.title.trim()
        val body = draft.body.trim()
        val tags = if (draft.tags.isBlank()) emptyList() else draft.tags.split(',').map { it.normalizedQuestionTag() }
        val errors = current.copy(
            titleError = if (title.isEmpty() || title.length > QUESTION_TITLE_MAX) R.string.forum_invalid_title else null,
            bodyError = if (body.isEmpty() || body.length > QUESTION_BODY_MAX) R.string.forum_invalid_body else null,
            tagsError = if (tags.size > QUESTION_TAG_COUNT || tags.any { !it.isQuestionTag() } ||
                tags.distinct().size != tags.size) R.string.forum_invalid_tags else null,
            error = null
        )
        if (errors.titleError != null || errors.bodyError != null || errors.tagsError != null) {
            _form.value = errors
            return
        }
        _form.value = errors.copy(saving = true)
        viewModelScope.launch {
            try {
                questions.createQuestion(QuestionDetails(title, body, tags, draft.schoolId))
                finishPublication()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val reason = (failure as? QuestionFailure)?.reason
                when (reason) {
                    Reason.CREATED_RESULT_UNAVAILABLE -> finishPublication()
                    Reason.PUBLICATION_UNCERTAIN -> {
                        _form.update { it.copy(saving = false, uncertain = true, error = R.string.forum_publish_uncertain) }
                        resetFilters()
                    }
                    else -> _form.update { it.copy(saving = false, error = failure.forumError()) }
                }
            }
        }
    }

    private fun finishPublication() {
        resetFilters()
        _state.update { it.copy(published = true) }
        _form.update { it.copy(saving = false, finished = true) }
    }
}

private suspend fun <T> catalogRequest(load: suspend () -> T): T? =
    try {
        withTimeoutOrNull(5_000) { load() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

private fun Exception.forumError(): Int = when ((this as? QuestionFailure)?.reason) {
    Reason.CONFIGURATION_UNAVAILABLE -> R.string.activities_error_configuration
    Reason.PERMISSION_DENIED -> R.string.forum_access
    Reason.UNAVAILABLE -> R.string.activities_error_network
    Reason.INVALID_INPUT -> R.string.forum_invalid_question
    Reason.MALFORMED_DOCUMENT -> R.string.forum_bad_data
    else -> R.string.forum_error
}
