package rs.astasad.app.features.activities

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import java.time.Instant
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.School
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaTextField
import rs.astasad.app.ui.components.activityTypeLabel
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun ActivityCreateScreen(
    state: ActivityCreateState,
    onFormChange: (ActivityCreateField, (ActivityCreateForm) -> ActivityCreateForm) -> Unit,
    onSelectSchool: (String) -> Unit,
    onFindSchool: (String) -> Unit,
    onRetrySchools: () -> Unit,
    onSubmit: () -> Unit
) {
    ActivityFormLayout {
        if (!state.canCreate) {
            AstaErrorMessage(stringResource(R.string.activity_create_access_error))
            return@ActivityFormLayout
        }

        ActivityFormFields(state.form, state.fieldErrors, !state.busy, onFormChange) {
            CreateSchoolField(state, onSelectSchool, onFindSchool, onRetrySchools)
        }

        state.submitError?.let { AstaErrorMessage(stringResource(it)) }
        if (state.submitting) {
            CircularProgressIndicator()
            Text(stringResource(R.string.activity_create_saving), style = MaterialTheme.typography.bodyMedium)
        }
        AstaButton(
            label = stringResource(R.string.activity_create_submit),
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy && !state.loadingSchools,
            onClick = onSubmit
        )
    }
}

@Composable
internal fun ActivityFormLayout(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
            .padding(AstaDimens.screenPadding),
        verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)
    ) {
        content()
    }
}

@Composable
internal fun ActivityFormFields(
    form: ActivityCreateForm,
    errors: Map<ActivityCreateField, Int>,
    enabled: Boolean,
    onFormChange: (ActivityCreateField, (ActivityCreateForm) -> ActivityCreateForm) -> Unit,
    showSchedule: Boolean = true,
    schoolField: @Composable () -> Unit
) {
    ActivityFormTextField(errors, enabled, ActivityCreateField.TITLE, form.title, R.string.activity_create_name) {
        value -> onFormChange(ActivityCreateField.TITLE) { it.copy(title = value) }
    }
    ActivityFormTextField(
        errors, enabled, ActivityCreateField.DESCRIPTION, form.description, R.string.activity_create_description,
        singleLine = false
    ) { value -> onFormChange(ActivityCreateField.DESCRIPTION) { it.copy(description = value) } }

    CreateChoiceField(
        label = stringResource(R.string.activity_create_type),
        selected = form.type?.let { activityTypeLabel(it) },
        options = ActivityType.entries,
        display = { activityTypeLabel(it) },
        onSelect = { type -> onFormChange(ActivityCreateField.TYPE) { it.copy(type = type) } },
        enabled = enabled,
        error = errors[ActivityCreateField.TYPE]
    )
    schoolField()

    if (showSchedule) {
        val dateHint = stringResource(R.string.activity_create_date_hint)
        ActivityFormTextField(
            errors, enabled, ActivityCreateField.START, form.startsAt, R.string.activity_create_start, hint = dateHint
        ) { value -> onFormChange(ActivityCreateField.START) { it.copy(startsAt = value) } }
        ActivityFormTextField(
            errors, enabled, ActivityCreateField.END, form.endsAt, R.string.activity_create_end, hint = dateHint
        ) { value -> onFormChange(ActivityCreateField.END) { it.copy(endsAt = value) } }
    }
    ActivityFormTextField(errors, enabled, ActivityCreateField.LOCATION, form.location, R.string.activity_detail_location) {
        value -> onFormChange(ActivityCreateField.LOCATION) { it.copy(location = value) }
    }
    ActivityFormTextField(
        errors, enabled, ActivityCreateField.CAPACITY, form.capacity, R.string.activity_detail_capacity,
        keyboardType = KeyboardType.Number
    ) { value -> onFormChange(ActivityCreateField.CAPACITY) { it.copy(capacity = value) } }
    ActivityFormTextField(
        errors, enabled, ActivityCreateField.COST, form.cost, R.string.activity_create_cost, keyboardType = KeyboardType.Decimal,
        hint = stringResource(R.string.activity_create_cost_hint)
    ) { value -> onFormChange(ActivityCreateField.COST) { it.copy(cost = value) } }
}

@Composable
private fun ActivityFormTextField(
    errors: Map<ActivityCreateField, Int>,
    enabled: Boolean,
    field: ActivityCreateField,
    value: String,
    label: Int,
    singleLine: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    hint: String? = null,
    onChange: (String) -> Unit
) {
    AstaTextField(
        value, onChange, stringResource(label), modifier = Modifier.fillMaxWidth(), enabled = enabled,
        supportingText = hint, errorMessage = errors[field]?.let { stringResource(it) },
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType), singleLine = singleLine
    )
}

@Composable
private fun CreateSchoolField(
    state: ActivityCreateState,
    onSelect: (String) -> Unit,
    onFind: (String) -> Unit,
    onRetry: () -> Unit
) {
    val label = stringResource(R.string.activity_detail_school)
    val error = state.fieldErrors[ActivityCreateField.SCHOOL]
    val enabled = !state.busy && !state.loadingSchools
    if (state.canSelectSchool) {
        CreateChoiceField(
            label = label,
            selected = state.school?.let { stringResource(R.string.activity_create_school_option, it.name, it.city) },
            options = state.schoolOptions,
            display = { stringResource(R.string.activity_create_school_option, it.name, it.city) },
            onSelect = { onSelect(it.id) },
            enabled = enabled && state.schoolOptions.isNotEmpty(),
            error = error
        )
        var showLookup by rememberSaveable { mutableStateOf(false) }
        var schoolId by rememberSaveable { mutableStateOf("") }
        TextButton(onClick = { showLookup = !showLookup }, enabled = enabled) {
            Text(stringResource(if (showLookup) R.string.activity_create_hide_school_lookup else R.string.activity_create_school_lookup))
        }
        if (showLookup) {
            AstaTextField(
                schoolId, { schoolId = it }, stringResource(R.string.activity_create_school_id),
                modifier = Modifier.fillMaxWidth(), enabled = enabled
            )
            OutlinedButton(onClick = { onFind(schoolId) }, enabled = enabled, shape = MaterialTheme.shapes.medium) {
                Text(stringResource(R.string.activity_create_find_school))
            }
        }
    } else {
        Text(label, style = MaterialTheme.typography.labelLarge)
        state.school?.let { Text(it.name, style = MaterialTheme.typography.bodyMedium) }
        error?.let { AstaErrorMessage(stringResource(it)) }
    }
    if (state.loadingSchools) {
        CircularProgressIndicator()
        Text(stringResource(R.string.activity_create_loading_schools), style = MaterialTheme.typography.bodyMedium)
    }
    state.schoolLoadError?.let {
        AstaErrorMessage(stringResource(it))
        OutlinedButton(onClick = onRetry, enabled = enabled, shape = MaterialTheme.shapes.medium) {
            Text(stringResource(R.string.auth_retry))
        }
    }
}

@Composable
private fun <T> CreateChoiceField(
    label: String,
    selected: String?,
    options: List<T>,
    display: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    enabled: Boolean,
    error: Int?
) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Box {
            OutlinedButton(
                onClick = { expanded = true }, modifier = Modifier.fillMaxWidth(),
                enabled = enabled, shape = MaterialTheme.shapes.medium
            ) {
                Text(selected ?: stringResource(R.string.activity_create_choose, label))
            }
            DropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
                options.forEach { option ->
                    DropdownMenuItem(text = { Text(display(option)) }, onClick = {
                        expanded = false
                        onSelect(option)
                    })
                }
            }
        }
        error?.let { AstaErrorMessage(stringResource(it)) }
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun ActivityCreateScreenPreview() {
    val school = School("preview", "Akademija Svetionik", "Novi Sad", "Primer", Instant.EPOCH, Instant.EPOCH)
    AstaTheme {
        ActivityCreateScreen(
            ActivityCreateState(
                canCreate = true, canSelectSchool = true, schoolOptions = listOf(school), school = school,
                form = ActivityCreateForm(
                    title = "Radionica elektronike", type = ActivityType.WORKSHOP, startsAt = "12.12.2026. 10:00"
                )
            ),
            onFormChange = { _, _ -> }, onSelectSchool = {}, onFindSchool = {}, onRetrySchools = {}, onSubmit = {}
        )
    }
}
