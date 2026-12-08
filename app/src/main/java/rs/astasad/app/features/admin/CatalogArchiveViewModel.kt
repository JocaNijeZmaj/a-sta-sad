package rs.astasad.app.features.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import rs.astasad.app.R
import rs.astasad.app.data.repository.CatalogFailure
import rs.astasad.app.data.repository.ProgramRepository
import rs.astasad.app.data.repository.SchoolDetails
import rs.astasad.app.data.repository.SchoolRepository

internal data class CatalogEntry(
    val id: String,
    val label: String,
    val description: String = "",
    val city: String = "",
    val website: String = ""
)

internal data class CatalogEditor(
    val id: String? = null,
    val name: String = "",
    val description: String = "",
    val city: String = "",
    val website: String = ""
)

internal data class CatalogArchiveState(
    val school: CatalogEntry? = null,
    val entries: List<CatalogEntry> = emptyList(),
    val loading: Boolean = false,
    val saving: Boolean = false,
    val needsReload: Boolean = false,
    val message: Int? = null,
    val editor: CatalogEditor? = null
) {
    val busy get() = loading || saving
}

internal class CatalogArchiveViewModel(
    private val schools: SchoolRepository,
    private val programs: ProgramRepository
) : ViewModel() {
    private val _state = MutableStateFlow(CatalogArchiveState())
    val state = _state.asStateFlow()

    fun showSchools() = load(null)

    fun showPrograms(school: CatalogEntry) {
        if (_state.value.school == null && school in _state.value.entries) load(school)
    }

    fun refresh() = load(_state.value.school)

    private fun load(school: CatalogEntry?) {
        if (_state.value.busy) return
        _state.value = CatalogArchiveState(school = school, loading = true)
        viewModelScope.launch { readEntries(school) }
    }

    fun edit(entry: CatalogEntry?) {
        val current = _state.value
        if (current.busy || current.needsReload || (entry != null && entry !in current.entries)) return
        _state.update {
            it.copy(
                editor = entry?.let { row -> CatalogEditor(row.id, row.label, row.description, row.city, row.website) }
                    ?: CatalogEditor(),
                message = null
            )
        }
    }

    fun changeEditor(change: (CatalogEditor) -> CatalogEditor) {
        _state.update { current ->
            if (current.busy) current else current.copy(editor = current.editor?.let(change), message = null)
        }
    }

    fun closeEditor() {
        _state.update { if (it.busy) it else it.copy(editor = null, message = null) }
    }

    fun save() {
        val current = _state.value
        val form = current.editor ?: return
        val school = current.school
        if (current.busy) return
        val name = form.name.trim()
        val description = form.description.trim()
        val city = form.city.trim()
        if (name.isEmpty() || description.isEmpty() || (school == null && city.isEmpty())) {
            _state.update { it.copy(message = R.string.catalog_editor_required) }
            return
        }
        _state.update { it.copy(saving = true, message = null) }
        viewModelScope.launch {
            try {
                val confirmed = withTimeoutOrNull(20_000) {
                    if (school == null) {
                        val details = SchoolDetails(name, city, description, form.website.trim().ifEmpty { null })
                        if (form.id == null) schools.createSchool(details) else schools.updateSchool(form.id, details)
                    } else {
                        if (form.id == null) programs.createProgram(school.id, name, description)
                        else programs.updateProgram(form.id, name, description)
                    }
                    true
                }
                if (confirmed != true) throw CatalogFailure(CatalogFailure.Reason.UNAVAILABLE)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val reason = (failure as? CatalogFailure)?.reason
                val message = when (reason) {
                    CatalogFailure.Reason.PERMISSION_DENIED, CatalogFailure.Reason.UNAUTHENTICATED ->
                        R.string.catalog_archive_denied
                    CatalogFailure.Reason.INVALID_INPUT -> R.string.catalog_editor_required
                    else -> R.string.catalog_editor_unconfirmed
                }
                val needsReload = message == R.string.catalog_editor_unconfirmed
                _state.update {
                    it.copy(saving = false, message = message, needsReload = needsReload,
                        editor = if (needsReload) null else form)
                }
                return@launch
            }
            _state.update { it.copy(saving = false, loading = true, editor = null, message = R.string.catalog_editor_saved) }
            readEntries(school)
        }
    }

    fun archive(entry: CatalogEntry) {
        val current = _state.value
        if (current.busy || current.needsReload || entry !in current.entries) return
        _state.update { it.copy(saving = true, message = null) }
        viewModelScope.launch {
            try {
                if (current.school == null) schools.deleteSchool(entry.id) else programs.deleteProgram(entry.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val message = when ((failure as? CatalogFailure)?.reason) {
                    CatalogFailure.Reason.PERMISSION_DENIED, CatalogFailure.Reason.UNAUTHENTICATED -> R.string.catalog_archive_denied
                    CatalogFailure.Reason.STALE_REVISION, CatalogFailure.Reason.NOT_FOUND -> R.string.catalog_archive_changed
                    else -> R.string.catalog_archive_unconfirmed
                }
                _state.update { it.copy(saving = false, needsReload = true, message = message) }
                return@launch
            }
            _state.update {
                it.copy(entries = it.entries - entry, saving = false, loading = true, message = R.string.catalog_archive_success)
            }
            readEntries(current.school)
        }
    }

    private suspend fun readEntries(school: CatalogEntry?) {
        try {
            val entries = withTimeoutOrNull(15_000) {
                if (school == null) schools.listSchools().map { CatalogEntry(it.id, it.name, it.description, it.city, it.website.orEmpty()) }
                else programs.listPrograms(school.id).map { CatalogEntry(it.id, it.title, it.description) }
            }
            if (entries == null) {
                _state.update { it.copy(loading = false, needsReload = true, message = R.string.catalog_archive_load_error) }
            } else {
                _state.update { it.copy(entries = entries, loading = false) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _state.update { it.copy(loading = false, needsReload = true, message = R.string.catalog_archive_load_error) }
        }
    }
}
