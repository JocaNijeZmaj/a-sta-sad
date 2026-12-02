package rs.astasad.app.features.activities

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import rs.astasad.app.data.repository.SchoolRepository
import rs.astasad.app.data.model.PromoActivity

internal suspend fun SchoolRepository.activitySchoolName(id: String): String? =
    try {
        withTimeoutOrNull(5_000) { getSchool(id)?.name?.takeIf { it.isNotBlank() } }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

internal suspend fun SchoolRepository.resolveActivitySchoolNames(
    page: List<PromoActivity>,
    knownIds: Set<String>
): Map<String, String> = coroutineScope {
    val missing = page.map { it.schoolId }.distinct().filterNot(knownIds::contains)
    val lookups = missing.associateWith { id -> async { activitySchoolName(id) } }
    lookups.mapNotNull { (id, result) -> result.await()?.let { id to it } }.toMap()
}
