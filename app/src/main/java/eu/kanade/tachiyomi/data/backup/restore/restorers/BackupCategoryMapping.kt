package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import tachiyomi.domain.category.model.Category

internal fun remapBackupCategoryId(
    id: String,
    backupCategoriesById: Map<String, BackupCategory>,
    categoriesByName: Map<String, Category>,
): String? {
    // The implicit system category is intentionally absent from the backed-up table.
    if (id == Category.UNCATEGORIZED_ID.toString()) return id
    return backupCategoriesById[id]?.name?.let { categoriesByName[it]?.id?.toString() }
}
