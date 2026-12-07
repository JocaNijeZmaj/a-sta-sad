package rs.astasad.app.features.forum

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import rs.astasad.app.R
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.Answer
import rs.astasad.app.data.model.ForumContentStatus
import rs.astasad.app.data.model.Question
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.ANSWER_BODY_MAX
import rs.astasad.app.data.repository.AnswerCursor
import rs.astasad.app.data.repository.AnswerFailure
import rs.astasad.app.data.repository.AnswerFailure.Reason
import rs.astasad.app.data.repository.AnswerRepository
import rs.astasad.app.data.repository.AnswerSort
import rs.astasad.app.data.repository.QuestionFailure
import rs.astasad.app.data.repository.QuestionRepository
import rs.astasad.app.data.repository.SchoolRepository

internal data class AnswerDraft(
    val text: String = "",
    val existing: Answer? = null,
    val requestId: String = UUID.randomUUID().toString(),
    val uncertain: Boolean = false
)

internal data class QuestionDetailState(
    val question: Question? = null,
    val schoolName: String? = null,
    val answers: List<Answer> = emptyList(),
    val sort: AnswerSort = AnswerSort.NEWEST,
    val next: AnswerCursor? = null,
    val draft: AnswerDraft = AnswerDraft(),
    val loading: Boolean = true,
    val missing: Boolean = false,
    val saving: Boolean = false,
    val uncertainRemoval: Answer? = null,
    val error: Int? = null,
    val writeError: Int? = null,
    val notice: Int? = null
)

internal class QuestionDetailViewModel(
    private val questionId: String,
    val viewer: UserProfile,
    private val questions: QuestionRepository,
    private val answers: AnswerRepository,
    private val schools: SchoolRepository,
    val writesAvailable: Boolean = true
) : ViewModel() {
    val eligible = viewer.status == AccountStatus.ACTIVE &&
        viewer.role in setOf(UserRole.STUDENT, UserRole.PROFESSOR)
    private val canWrite get() = eligible && writesAvailable
    private val _state = MutableStateFlow(QuestionDetailState())
    val state = _state.asStateFlow()
    private var load: Job? = null

    init { refresh() }

    fun refresh() {
        load?.cancel()
        fetch()
    }

    fun selectSort(sort: AnswerSort) {
        if (_state.value.saving || sort == _state.value.sort) return
        _state.update { it.copy(sort = sort, answers = emptyList(), next = null) }
        refresh()
    }

    fun loadMore() {
        if (load?.isActive == true || _state.value.saving) return
        _state.value.next?.let(::fetch)
    }

    fun retry() {
        if (load?.isActive != true && !_state.value.saving) {
            val current = _state.value
            if (current.answers.isNotEmpty() && current.next != null) fetch(current.next) else refresh()
        }
    }

    private fun fetch(after: AnswerCursor? = null) {
        val sort = _state.value.sort
        _state.update { it.copy(loading = true, missing = false, error = null) }
        load = viewModelScope.launch {
            try {
                if (after == null) {
                    val question = questions.getQuestion(questionId)
                    if (question == null || question.status != ForumContentStatus.PUBLISHED) {
                        _state.update {
                            it.copy(question = null, answers = emptyList(), next = null, missing = true, loading = false)
                        }
                        return@launch
                    }
                    val previous = _state.value
                    val schoolName = if (previous.question?.schoolId == question.schoolId && previous.schoolName != null) {
                        previous.schoolName
                    } else question.schoolId?.let { lookupSchool(it) }
                    _state.update { it.copy(question = question, schoolName = schoolName, answers = emptyList(), next = null) }
                }
                val page = answers.listAnswerPage(questionId, sort, after)
                _state.update {
                    val visible = page.answers.filter { it.questionId == questionId && it.status == ForumContentStatus.PUBLISHED }
                    it.copy(answers = (it.answers + visible).distinctBy(Answer::id), next = page.next, loading = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _state.update { current ->
                    val denied = failure is QuestionFailure && failure.reason == QuestionFailure.Reason.PERMISSION_DENIED ||
                        failure is AnswerFailure && failure.reason == Reason.PERMISSION_DENIED
                    if (denied) current.copy(
                        question = null, schoolName = null, answers = emptyList(), next = null, draft = AnswerDraft(),
                        loading = false, error = failure.messageId()
                    ) else current.copy(loading = false, error = failure.messageId())
                }
            }
        }
    }

    fun changeDraft(text: String) {
        _state.update {
            if (!canWrite || it.saving || it.draft.uncertain || it.uncertainRemoval != null) it
            else it.copy(draft = it.draft.copy(text = text), writeError = null, notice = null)
        }
    }

    fun startEdit(answer: Answer) {
        _state.update {
            if (!allowsWrite(it) || it.uncertainRemoval != null || it.draft.uncertain || answer.authorId != viewer.id || answer !in it.answers) it
            else it.copy(draft = AnswerDraft(answer.body, answer), writeError = null, notice = null)
        }
    }

    fun cancelEdit() {
        _state.update {
            if (it.saving || it.draft.uncertain || it.draft.existing == null) it
            else it.copy(draft = AnswerDraft(), writeError = null)
        }
    }

    fun submit() {
        val current = _state.value
        if (!allowsWrite(current)) return
        if (current.draft.uncertain || current.uncertainRemoval != null) {
            reconcileWrite(current)
            return
        }
        val draft = current.draft
        val body = draft.text.trim()
        if (body.isBlank() || body.length > ANSWER_BODY_MAX) {
            _state.update { it.copy(writeError = R.string.answer_invalid_body) }
            return
        }
        val existing = draft.existing
        if (existing != null && (existing.authorId != viewer.id || existing.questionId != questionId)) return
        mutate(if (existing == null) R.string.answer_published else R.string.answer_edited) {
            if (existing == null) answers.createAnswer(questionId, body, draft.requestId)
            else answers.updateOwnAnswer(existing.id, body, existing.updatedAt)
        }
    }

    fun remove(answer: Answer) {
        val current = _state.value
        if (!allowsWrite(current) || current.draft.uncertain || current.uncertainRemoval != null || answer.authorId != viewer.id || answer !in current.answers) return
        mutate(R.string.answer_removed, removed = answer) { answers.deleteOwnAnswer(answer.id, answer.updatedAt) }
    }

    private fun allowsWrite(current: QuestionDetailState) =
        canWrite && !current.loading && !current.saving && current.question?.status == ForumContentStatus.PUBLISHED

    private fun mutate(notice: Int, removed: Answer? = null, write: suspend () -> Unit) {
        _state.update { it.copy(saving = true, writeError = null, notice = null) }
        viewModelScope.launch {
            try {
                write()
                finishWrite(notice, removed?.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val reason = (failure as? AnswerFailure)?.reason
                when {
                    reason == Reason.PUBLISHED_RESULT_UNAVAILABLE -> finishWrite(notice, removed?.id)
                    reason == Reason.WRITE_UNCERTAIN -> {
                        _state.update {
                            it.copy(
                                saving = false, draft = if (removed != null) it.draft else it.draft.copy(uncertain = true),
                                uncertainRemoval = removed,
                                writeError = if (removed != null) R.string.answer_removal_uncertain else R.string.answer_write_uncertain
                            )
                        }
                        refresh()
                    }
                    reason == Reason.CONFLICT || reason == Reason.NOT_FOUND -> {
                        _state.update {
                            it.copy(
                                saving = false, writeError = failure.messageId(),
                                draft = if (it.draft.existing != null || it.draft.uncertain) AnswerDraft() else it.draft
                            )
                        }
                        refresh()
                    }
                    else -> _state.update { it.copy(saving = false, writeError = failure.messageId()) }
                }
            }
        }
    }

    private fun reconcileWrite(current: QuestionDetailState) {
        val removed = current.uncertainRemoval
        val draft = current.draft
        val prior = draft.existing
        val id = removed?.id ?: prior?.id ?: draft.requestId
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                val confirmed = answers.getAnswer(questionId, id)
                val notice = when {
                    removed != null && confirmed == null -> R.string.answer_removed
                    removed == null && confirmed?.authorId == viewer.id && confirmed.body == draft.text.trim() &&
                        (prior == null || confirmed.updatedAt > prior.updatedAt) ->
                        if (prior == null) R.string.answer_published else R.string.answer_edited
                    else -> null
                }
                if (notice != null) finishWrite(notice, removed?.id)
                else _state.update { it.copy(saving = false) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update { it.copy(saving = false) }
            }
        }
    }

    private fun finishWrite(notice: Int, removedId: String?) {
        _state.update {
            val keepDraft = removedId != null && it.draft.existing?.id != removedId
            it.copy(draft = if (keepDraft) it.draft else AnswerDraft(), saving = false, notice = notice, writeError = null, uncertainRemoval = null)
        }
        refresh()
    }

    private suspend fun lookupSchool(id: String): String? = try {
        withTimeoutOrNull(5_000) { schools.getSchool(id)?.name }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

private fun Exception.messageId(): Int = when (this) {
    is AnswerFailure -> when (reason) {
        Reason.PERMISSION_DENIED -> R.string.forum_access
        Reason.INVALID_INPUT -> R.string.answer_invalid_body
        Reason.INVALID_DATA -> R.string.answer_bad_data
        Reason.NOT_FOUND -> R.string.answer_missing
        Reason.CONFLICT -> R.string.answer_conflict
        Reason.UNAVAILABLE -> R.string.activities_error_network
        Reason.WRITE_UNAVAILABLE -> R.string.answer_write_unavailable
        else -> R.string.forum_error
    }
    is QuestionFailure -> when (reason) {
        QuestionFailure.Reason.PERMISSION_DENIED -> R.string.forum_access
        QuestionFailure.Reason.MALFORMED_DOCUMENT -> R.string.forum_bad_data
        QuestionFailure.Reason.UNAVAILABLE -> R.string.activities_error_network
        else -> R.string.forum_error
    }
    else -> R.string.forum_error
}
