package eu.kanade.tachiyomi.ui.manga

import eu.kanade.core.util.addOrRemove

/** Selection uses visible ordering, but always commits to the complete chapter state. */
internal class MangaChapterSelection(
    private val selectedChapterIds: HashSet<Long>,
    private val selectedPositions: Array<Int>,
) {
    fun toggle(
        state: MangaViewModel.State.Success,
        item: ChapterList.Item,
        selected: Boolean,
        fromLongPress: Boolean = false,
    ): MangaViewModel.State.Success {
        val visible = state.processedChapters.toMutableList()
        val index = visible.indexOfFirst { it.id == item.id }
        if (index < 0 || visible[index].selected == selected) return state

        // Recompute anchors after filtering or sorting changes, rather than retaining stale indices.
        val first = visible.indexOfFirst { it.selected }
        val last = visible.indexOfLast { it.selected }
        visible[index] = visible[index].copy(selected = selected)
        selectedChapterIds.addOrRemove(item.id, selected)

        if (selected && fromLongPress && first >= 0) {
            val range = when {
                index < first -> index + 1..<first
                index > last -> last + 1..<index
                else -> IntRange.EMPTY
            }
            range.forEach { position ->
                val between = visible[position]
                visible[position] = between.copy(selected = true)
                selectedChapterIds.add(between.id)
            }
        }
        selectedPositions[0] = visible.indexOfFirst { it.selected }
        selectedPositions[1] = visible.indexOfLast { it.selected }

        val selectionById = visible.associate { it.id to it.selected }
        return state.copy(
            chapters = state.chapters.map { chapter ->
                selectionById[chapter.id]?.let { chapter.copy(selected = it) } ?: chapter
            },
        )
    }
}
