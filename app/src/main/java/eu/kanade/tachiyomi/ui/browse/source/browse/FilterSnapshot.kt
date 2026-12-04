package eu.kanade.tachiyomi.ui.browse.source.browse

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.builtin.base.BaseAlignedMangaSource
import eu.kanade.tachiyomi.source.builtin.base.copyFilterStates
import eu.kanade.tachiyomi.source.model.FilterList

internal fun Source.snapshotFilters(filters: FilterList): FilterList =
    if (this is BaseAlignedMangaSource) snapshotFilters(filters) else copyFilterStates(filters, getFilterList())
