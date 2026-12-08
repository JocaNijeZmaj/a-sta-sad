package rs.astasad.app.features.forum

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import rs.astasad.app.R
import rs.astasad.app.data.model.ForumContentStatus
import rs.astasad.app.data.model.Question
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaCard
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaTextField
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun ForumScreen(model: ForumViewModel, onCreate: (() -> Unit)?, onOpen: (String) -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(AstaDimens.screenPadding),
        verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                if (state.published) Text(stringResource(R.string.forum_published))
                if (onCreate != null) AstaButton(stringResource(R.string.forum_create), onClick = onCreate)
                AstaTextField(
                    state.search, model::changeSearch, stringResource(R.string.forum_search),
                    modifier = Modifier.fillMaxWidth(), supportingText = stringResource(R.string.forum_search_scope)
                )
                ForumSchoolPicker(
                    state.schoolNames, state.schoolFilter, R.string.forum_all_schools, model::selectSchool
                )
                if (state.schoolsFailed) {
                    AstaErrorMessage(stringResource(R.string.forum_schools_error))
                    TextButton(onClick = model::loadSchools) { Text(stringResource(R.string.auth_retry)) }
                }
                AstaTextField(
                    state.tagInput, model::changeTagInput, stringResource(R.string.forum_tag_filter),
                    modifier = Modifier.fillMaxWidth(), errorMessage = state.tagError?.let { stringResource(it) }
                )
                Row {
                    TextButton(onClick = model::applyTag) { Text(stringResource(R.string.forum_apply_tag)) }
                    TextButton(onClick = model::resetFilters) { Text(stringResource(R.string.activities_reset_filters)) }
                }
                state.tagFilter?.let { Text(stringResource(R.string.forum_active_tag, it)) }
            }
        }
        val visible = state.visibleQuestions
        items(visible, key = Question::id) { question ->
            ForumQuestionCard(
                question, state.schoolNames[question.schoolId],
                model.viewer.displayName.takeIf { model.viewer.id == question.authorId },
                onOpen = { onOpen(question.id) }
            )
        }
        item {
            when {
                state.loading -> CircularProgressIndicator()
                state.error != null -> {
                    AstaErrorMessage(stringResource(checkNotNull(state.error)))
                    AstaButton(stringResource(R.string.auth_retry), onClick = model::retry)
                }
                else -> {
                    if (visible.isEmpty()) {
                        Text(stringResource(if (state.search.isBlank()) R.string.forum_empty else R.string.forum_empty_search))
                    }
                    if (state.next != null) {
                        AstaButton(stringResource(R.string.forum_load_more), onClick = model::loadMore)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ForumQuestionCard(
    question: Question, schoolName: String?, authorName: String?,
    expanded: Boolean = false, onOpen: (() -> Unit)? = null
) {
    val width = Modifier.fillMaxWidth()
    AstaCard(modifier = if (onOpen == null) width else width.clickable(onClick = onOpen)) {
        Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
            val typography = MaterialTheme.typography
            Text(question.title, style = typography.titleMedium)
            Text(
                question.body, style = typography.bodyMedium, maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis
            )
            if (question.tags.isNotEmpty()) {
                Text(question.tags.joinToString(" · "), style = typography.bodySmall)
            }
            if (question.schoolId != null) {
                Text(schoolName ?: stringResource(R.string.activity_school_unavailable), style = typography.bodySmall)
            }
            Text(
                stringResource(
                    R.string.forum_author_date, authorName ?: stringResource(R.string.forum_private_author),
                    questionDate.format(question.createdAt)
                ),
                style = typography.bodySmall
            )
            Text(
                pluralStringResource(R.plurals.forum_answer_count, question.publishedAnswerCount, question.publishedAnswerCount),
                style = typography.labelLarge
            )
        }
    }
}

@Composable
internal fun ForumSchoolPicker(
    schoolNames: Map<String, String>, selected: String?, defaultLabel: Int, onSelect: (String?) -> Unit,
    enabled: Boolean = true
) {
    var expanded by remember { mutableStateOf(false) }
    val label = stringResource(defaultLabel)
    Column {
        OutlinedButton(onClick = { expanded = true }, enabled = enabled && schoolNames.isNotEmpty()) {
            Text(schoolNames[selected] ?: label)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text(label) }, onClick = {
                expanded = false
                onSelect(null)
            })
            schoolNames.entries.sortedBy { it.value }.forEach { (id, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = {
                    expanded = false
                    onSelect(id)
                })
            }
        }
    }
}

internal val questionDate = DateTimeFormatter.ofPattern("d. M. yyyy. 'u' HH:mm", Locale.forLanguageTag("sr-Latn-RS"))
    .withZone(ZoneId.of("Europe/Belgrade"))

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun ForumQuestionPreview() {
    AstaTheme {
        ForumQuestionCard(
            Question(
                "demo", "demo-author", "Kako izgleda dan otvorenih vrata?", "Zanima me obilazak laboratorije.",
                ForumContentStatus.PUBLISHED, Instant.parse("2026-12-01T14:30:00Z"), Instant.parse("2026-12-01T14:30:00Z"),
                schoolId = "demo-school", tags = listOf("obilazak"), publishedAnswerCount = 2
            ),
            "Akademija Svetionik", null
        )
    }
}
