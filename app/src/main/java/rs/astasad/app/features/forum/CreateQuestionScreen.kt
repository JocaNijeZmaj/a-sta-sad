package rs.astasad.app.features.forum

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import rs.astasad.app.R
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaTextField
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun CreateQuestionScreen(
    form: QuestionFormState,
    schools: ForumState,
    onChange: ((QuestionDraft) -> QuestionDraft) -> Unit,
    onPublish: () -> Unit,
    onRetrySchools: () -> Unit
) {
    val enabled = !form.saving && !form.uncertain && !form.finished
    val fullWidth = Modifier.fillMaxWidth()
    Column(
        modifier = Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(AstaDimens.screenPadding),
        verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)
    ) {
        AstaTextField(
            form.draft.title, { value -> onChange { it.copy(title = value) } },
            stringResource(R.string.forum_question_title), fullWidth, enabled,
            errorMessage = form.titleError?.let { stringResource(it) }
        )
        AstaTextField(
            form.draft.body, { value -> onChange { it.copy(body = value) } },
            stringResource(R.string.forum_question_body), fullWidth, enabled,
            errorMessage = form.bodyError?.let { stringResource(it) }, singleLine = false
        )
        AstaTextField(
            form.draft.tags, { value -> onChange { it.copy(tags = value) } },
            stringResource(R.string.forum_question_tags), fullWidth, enabled,
            supportingText = stringResource(R.string.forum_question_tags_hint),
            errorMessage = form.tagsError?.let { stringResource(it) }
        )
        ForumSchoolPicker(
            schools.schoolNames, form.draft.schoolId, R.string.forum_no_school,
            { id -> onChange { it.copy(schoolId = id) } }, enabled
        )
        if (schools.loadingSchools) Text(stringResource(R.string.forum_schools_loading))
        if (schools.schoolsFailed) {
            AstaErrorMessage(stringResource(R.string.forum_schools_error))
            TextButton(onClick = onRetrySchools, enabled = enabled) { Text(stringResource(R.string.auth_retry)) }
        }
        form.error?.let { AstaErrorMessage(stringResource(it)) }
        if (form.saving) {
            CircularProgressIndicator()
            Text(stringResource(R.string.forum_saving))
        }
        AstaButton(stringResource(R.string.forum_publish), onClick = onPublish, modifier = fullWidth, enabled = enabled)
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun CreateQuestionPreview() {
    AstaTheme {
        CreateQuestionScreen(
            QuestionFormState(draft = QuestionDraft("Da li je potreban portfolio?", "", "upis")),
            ForumState(schoolNames = mapOf("demo" to "Akademija Svetionik"), loading = false),
            onChange = {}, onPublish = {}, onRetrySchools = {}
        )
    }
}
