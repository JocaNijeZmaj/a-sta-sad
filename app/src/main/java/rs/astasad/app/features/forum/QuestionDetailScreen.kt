package rs.astasad.app.features.forum

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import java.time.Instant
import kotlinx.coroutines.launch
import rs.astasad.app.R
import rs.astasad.app.data.model.Answer
import rs.astasad.app.data.model.ForumContentStatus
import rs.astasad.app.data.model.Question
import rs.astasad.app.data.repository.AnswerSort
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaCard
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaTextField
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun QuestionDetailScreen(
    state: QuestionDetailState,
    viewerId: String,
    viewerName: String,
    eligible: Boolean,
    writesAvailable: Boolean,
    onRetry: () -> Unit,
    onSort: (AnswerSort) -> Unit,
    onMore: () -> Unit,
    onDraft: (String) -> Unit,
    onSubmit: () -> Unit,
    onEdit: (Answer) -> Unit,
    onCancelEdit: () -> Unit,
    onRemove: (Answer) -> Unit
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var removeId by rememberSaveable { mutableStateOf<String?>(null) }
    val question = state.question
    val canWrite = eligible && writesAvailable && question != null
    val controlsEnabled = !state.saving && !state.loading
    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        state = listState,
        contentPadding = PaddingValues(AstaDimens.screenPadding),
        verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)
    ) {
        if (question != null) {
            item {
                ForumQuestionCard(question, state.schoolName, viewerName.takeIf { viewerId == question.authorId }, expanded = true)
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                    state.notice?.let { Text(stringResource(it)) }
                    if (eligible && !writesAvailable) Text(stringResource(R.string.answer_write_unavailable))
                    if (canWrite) {
                        AnswerEditor(state, controlsEnabled, onDraft, onSubmit, onCancelEdit)
                    }
                    Text(stringResource(R.string.answer_list_title), style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                        FilterChip(
                            state.sort == AnswerSort.NEWEST, { onSort(AnswerSort.NEWEST) },
                            { Text(stringResource(R.string.answer_sort_newest)) }, enabled = !state.saving
                        )
                        FilterChip(
                            state.sort == AnswerSort.MOST_HELPFUL, { onSort(AnswerSort.MOST_HELPFUL) },
                            { Text(stringResource(R.string.answer_sort_helpful)) }, enabled = !state.saving
                        )
                    }
                }
            }
            items(state.answers, key = Answer::id) { answer ->
                val ownsAnswer = answer.authorId == viewerId
                AnswerCard(
                    answer, viewerName.takeIf { ownsAnswer }, accepted = question.acceptedAnswerId == answer.id,
                    showActions = canWrite && ownsAnswer, actionsEnabled = controlsEnabled && !state.draft.uncertain && state.uncertainRemoval == null,
                    onEdit = {
                        onEdit(answer)
                        scope.launch { listState.animateScrollToItem(1) }
                    },
                    onRemove = { removeId = answer.id }
                )
            }
        }
        item {
            when {
                state.loading -> CircularProgressIndicator()
                state.missing -> Text(stringResource(R.string.question_detail_missing))
                state.error != null -> {
                    AstaErrorMessage(stringResource(state.error))
                    AstaButton(stringResource(R.string.auth_retry), onClick = onRetry)
                }
                question != null -> {
                    if (state.answers.isEmpty()) Text(stringResource(R.string.answer_empty))
                    if (state.next != null) {
                        AstaButton(stringResource(R.string.answer_load_more), onClick = onMore, enabled = !state.saving)
                    }
                }
            }
        }
    }
    val removal = state.answers.firstOrNull { it.id == removeId }
    if (removal != null && canWrite && removal.authorId == viewerId) {
        AlertDialog(
            onDismissRequest = { removeId = null },
            title = { Text(stringResource(R.string.answer_remove)) },
            text = { Text(stringResource(R.string.answer_remove_confirmation)) },
            confirmButton = {
                TextButton(onClick = {
                    removeId = null
                    onRemove(removal)
                    scope.launch { listState.animateScrollToItem(1) }
                }, enabled = controlsEnabled) { Text(stringResource(R.string.answer_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { removeId = null }) { Text(stringResource(R.string.activity_edit_keep)) }
            }
        )
    }
}

@Composable
private fun AnswerEditor(
    state: QuestionDetailState, controlsEnabled: Boolean, onDraft: (String) -> Unit,
    onSubmit: () -> Unit, onCancelEdit: () -> Unit
) {
    val editing = state.draft.existing != null
    if (editing) Text(stringResource(R.string.answer_edit), style = MaterialTheme.typography.titleMedium)
    AstaTextField(
        state.draft.text, onDraft, stringResource(R.string.answer_body),
        modifier = Modifier.fillMaxWidth(), enabled = controlsEnabled && !state.draft.uncertain && state.uncertainRemoval == null, singleLine = false,
        errorMessage = state.writeError?.takeIf { it == R.string.answer_invalid_body }?.let { stringResource(it) }
    )
    state.writeError?.takeUnless { it == R.string.answer_invalid_body }?.let { AstaErrorMessage(stringResource(it)) }
    if (state.saving) {
        CircularProgressIndicator()
        Text(stringResource(R.string.answer_saving))
    }
    val action = when {
        state.draft.uncertain || state.uncertainRemoval != null -> R.string.answer_check_status
        editing -> R.string.activity_edit_save
        else -> R.string.answer_publish
    }
    AstaButton(stringResource(action), onClick = onSubmit, enabled = controlsEnabled)
    if (editing) {
        TextButton(onClick = onCancelEdit, enabled = !state.saving && !state.draft.uncertain) { Text(stringResource(R.string.answer_cancel_edit)) }
    }
}

@Composable
private fun AnswerCard(
    answer: Answer, authorName: String?, accepted: Boolean, showActions: Boolean, actionsEnabled: Boolean,
    onEdit: () -> Unit, onRemove: () -> Unit
) {
    AstaCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
            if (accepted) Text(
                stringResource(R.string.answer_accepted), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Text(answer.body, style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(
                    R.string.forum_author_date, authorName ?: stringResource(R.string.answer_author),
                    questionDate.format(answer.createdAt)
                ),
                style = MaterialTheme.typography.bodySmall
            )
            if (showActions) Row {
                TextButton(onClick = onEdit, enabled = actionsEnabled) { Text(stringResource(R.string.answer_edit)) }
                TextButton(onClick = onRemove, enabled = actionsEnabled) { Text(stringResource(R.string.answer_remove)) }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun QuestionDetailPreview() {
    val date = Instant.parse("2026-12-01T13:30:00Z")
    val answer = Answer("a", "q", "prof", "Radionica počinje kratkom uvodnom vežbom.", ForumContentStatus.PUBLISHED, date, date)
    val question = Question(
        "q", "student", "Kako izgleda radionica?", "Zanima me šta da pripremim.", ForumContentStatus.PUBLISHED,
        date, date, tags = listOf("radionica"), acceptedAnswerId = answer.id, publishedAnswerCount = 1
    )
    AstaTheme {
        QuestionDetailScreen(
            QuestionDetailState(question = question, answers = listOf(answer), loading = false),
            "viewer", "Demo korisnik", false, true, {}, {}, {}, {}, {}, {}, {}, {}
        )
    }
}
