package tachiyomi.domain.release.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.release.model.Release
import tachiyomi.domain.release.service.ReleaseService

@Inject
class GetApplicationRelease(
    private val service: ReleaseService,
) {
    suspend fun await(arguments: Arguments): Result {
        val release = service.latest(arguments) ?: return Result.NoNewUpdate

        // Check if latest version is different from current version
        val isNewVersion = isNewVersion(
            arguments.isNightly,
            arguments.commitCount,
            arguments.versionName,
            release.version,
        )
        return when {
            isNewVersion -> Result.NewUpdate(release)
            else -> Result.NoNewUpdate
        }
    }

    private fun isNewVersion(
        isNightly: Boolean,
        commitCount: Int,
        versionName: String,
        versionTag: String,
    ): Boolean {
        return if (isNightly) {
            // Forks can publish both channels in the same repository.
            val nightlyVersion = Regex("r([0-9]+)").matchEntire(versionTag)
                ?.groupValues?.get(1)?.toIntOrNull() ?: return false
            nightlyVersion > commitCount
        } else {
            if (versionTag.startsWith("r")) return false
            val newVersion = versionTag.replace("[^\\d.]".toRegex(), "")
            val oldVersion = versionName.replace("[^\\d.]".toRegex(), "")

            val newSemVer = newVersion.split(".").map { it.toInt() }
            val oldSemVer = oldVersion.split(".").map { it.toInt() }

            repeat(maxOf(newSemVer.size, oldSemVer.size)) { index ->
                val comparison = (newSemVer.getOrNull(index) ?: 0).compareTo(oldSemVer.getOrNull(index) ?: 0)
                if (comparison != 0) {
                    return comparison > 0
                }
            }

            false
        }
    }

    data class Arguments(
        val isFoss: Boolean,
        val isNightly: Boolean,
        val commitCount: Int,
        val versionName: String,
        val repository: String,
        val forceCheck: Boolean = false,
    )

    sealed interface Result {
        data class NewUpdate(val release: Release) : Result
        data object NoNewUpdate : Result
        data object OsTooOld : Result
    }
}
