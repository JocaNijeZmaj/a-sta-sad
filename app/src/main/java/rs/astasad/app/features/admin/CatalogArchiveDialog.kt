package rs.astasad.app.features.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import rs.astasad.app.R
import rs.astasad.app.ui.components.AstaCard
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaTextField
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@Composable
internal fun CatalogArchiveDialog(
    state: CatalogArchiveState,
    onSchools: () -> Unit,
    onPrograms: (CatalogEntry) -> Unit,
    onRefresh: () -> Unit,
    onArchive: (CatalogEntry) -> Unit,
    onEdit: (CatalogEntry?) -> Unit,
    onChange: ((CatalogEditor) -> CatalogEditor) -> Unit,
    onSave: () -> Unit,
    onCloseEditor: () -> Unit,
    onClose: () -> Unit
) {
    var pending by remember { mutableStateOf<CatalogEntry?>(null) }
    val confirmation = pending
    val school = state.school
    val editor = state.editor
    if (editor != null) {
        AlertDialog(
            onDismissRequest = onCloseEditor,
            title = { Text(stringResource(if (editor.id == null) R.string.catalog_editor_add else R.string.catalog_editor_edit)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)
                ) {
                    AstaTextField(editor.name, { value -> onChange { it.copy(name = value) } },
                        stringResource(R.string.catalog_editor_name), enabled = !state.saving)
                    if (school == null) {
                        AstaTextField(editor.city, { value -> onChange { it.copy(city = value) } },
                            stringResource(R.string.catalog_editor_city), enabled = !state.saving)
                        AstaTextField(editor.website, { value -> onChange { it.copy(website = value) } },
                            stringResource(R.string.catalog_editor_website), enabled = !state.saving)
                    }
                    AstaTextField(editor.description, { value -> onChange { it.copy(description = value) } },
                        stringResource(R.string.catalog_editor_description), enabled = !state.saving)
                    state.message?.let { AstaErrorMessage(stringResource(it)) }
                    if (state.saving) CircularProgressIndicator()
                }
            },
            confirmButton = { TextButton(onClick = onSave, enabled = !state.saving) { Text(stringResource(R.string.catalog_editor_save)) } },
            dismissButton = { TextButton(onClick = onCloseEditor, enabled = !state.saving) { Text(stringResource(R.string.activity_edit_keep)) } }
        )
        return
    }
    AlertDialog(
        onDismissRequest = {
            if (confirmation != null) pending = null
            else if (!state.saving) onClose()
        },
        title = {
            Text(when {
                confirmation != null -> stringResource(R.string.catalog_archive_confirm_title)
                school != null -> stringResource(R.string.catalog_archive_programs_for, school.label)
                else -> stringResource(R.string.catalog_archive_title)
            })
        },
        text = {
            if (confirmation != null) {
                Text(stringResource(R.string.catalog_archive_confirm_message, confirmation.label))
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                    state.message?.let {
                        if (state.needsReload) AstaErrorMessage(stringResource(it))
                        else Text(stringResource(it))
                    }
                    if (!state.busy && !state.needsReload) {
                        TextButton(onClick = { onEdit(null) }) {
                            Text(stringResource(if (school == null) R.string.catalog_editor_new_school else R.string.catalog_editor_new_program))
                        }
                    }
                    if (state.busy) {
                        CircularProgressIndicator()
                    } else if (state.needsReload) {
                        OutlinedButton(onClick = onRefresh) { Text(stringResource(R.string.auth_retry)) }
                    } else if (state.entries.isEmpty()) {
                        Text(stringResource(R.string.catalog_archive_empty))
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                            items(state.entries, key = CatalogEntry::id) { entry ->
                                AstaCard(modifier = Modifier.fillMaxWidth()) {
                                    Text(entry.label, style = MaterialTheme.typography.titleMedium)
                                    if (school == null) {
                                        TextButton(onClick = { onPrograms(entry) }) {
                                            Text(stringResource(R.string.catalog_archive_show_programs))
                                        }
                                    }
                                    TextButton(onClick = { onEdit(entry) }) {
                                        Text(stringResource(R.string.catalog_editor_edit))
                                    }
                                    OutlinedButton(onClick = { pending = entry }) {
                                        Text(stringResource(if (school == null) R.string.catalog_archive_school else R.string.catalog_archive_program))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (confirmation != null) {
                TextButton(onClick = {
                    pending = null
                    onArchive(confirmation)
                }) {
                    Text(stringResource(R.string.catalog_archive_confirm))
                }
            } else {
                TextButton(onClick = onClose, enabled = !state.saving) {
                    Text(stringResource(R.string.catalog_archive_close))
                }
            }
        },
        dismissButton = {
            if (confirmation != null) {
                TextButton(onClick = { pending = null }) { Text(stringResource(R.string.activity_edit_keep)) }
            } else if (school != null) {
                TextButton(onClick = onSchools, enabled = !state.busy) {
                    Text(stringResource(R.string.catalog_archive_show_schools))
                }
            }
        }
    )
}

@Preview(showBackground = true)
@Composable
private fun CatalogArchivePreview() {
    AstaTheme {
        CatalogArchiveDialog(
            CatalogArchiveState(entries = listOf(CatalogEntry("sample", "Akademija Vidik"))),
            onSchools = {}, onPrograms = {}, onRefresh = {}, onArchive = {}, onEdit = {},
            onChange = {}, onSave = {}, onCloseEditor = {}, onClose = {}
        )
    }
}
