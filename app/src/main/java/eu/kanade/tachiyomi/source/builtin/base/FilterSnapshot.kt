package eu.kanade.tachiyomi.source.builtin.base

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList

/** Copies values into fresh filters supplied by the source, preserving its concrete filter types. */
internal fun copyFilterStates(filters: FilterList, freshFilters: FilterList): FilterList {
    copyStates(filters, freshFilters)
    return freshFilters
}

private fun copyStates(filters: List<Filter<*>>, freshFilters: List<Filter<*>>) {
    require(filters.size == freshFilters.size) { "Filter definitions changed while copying" }
    filters.zip(freshFilters).forEach { (filter, fresh) ->
        require(filter !== fresh && filter.javaClass == fresh.javaClass && filter.name == fresh.name) {
            "Filter snapshots require fresh instances of the same concrete type"
        }
        if (filter is Filter.Group<*> && fresh is Filter.Group<*>) {
            require(filter.state.all { it is Filter<*> } && fresh.state.all { it is Filter<*> }) {
                "Filter groups must contain filter instances"
            }
            copyStates(filter.state.filterIsInstance<Filter<*>>(), fresh.state.filterIsInstance<Filter<*>>())
        } else {
            // Leaf states are immutable strings, booleans, integers or Sort.Selection values.
            @Suppress("UNCHECKED_CAST")
            (fresh as Filter<Any?>).state = when (val value = filter.state) {
                is Filter.Sort.Selection -> value.copy()
                else -> value
            }
        }
    }
}
