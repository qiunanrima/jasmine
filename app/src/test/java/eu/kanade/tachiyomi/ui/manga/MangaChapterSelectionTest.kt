package eu.kanade.tachiyomi.ui.manga

import android.content.Context
import eu.kanade.tachiyomi.data.download.model.Download
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import mihon.app.di.AppGraph
import mihon.app.di.appGraph
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

class MangaChapterSelectionTest {
    private val selectedIds = hashSetOf<Long>()
    private val positions = arrayOf(-1, -1)
    private val selection = MangaChapterSelection(selectedIds, positions)
    private lateinit var previousInjekt: InjektScope

    @BeforeEach
    fun setUp() {
        previousInjekt = Injekt
        Injekt = InjektScope(DefaultRegistrar())
        val context = mockk<Context>()
        val graph = mockk<AppGraph>(relaxed = true)
        Injekt.addSingleton<Context>(context)
        mockkStatic("mihon.app.di.AppGraphUtilsKt")
        every { context.appGraph } returns graph
        // Exercise the real downloadedFilter getter with the global override disabled.
        every { graph.basePreferences.downloadedOnly.get() } returns false
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic("mihon.app.di.AppGraphUtilsKt")
        Injekt = previousInjekt
    }

    @Test
    fun `selecting with unread filter retains hidden chapters and their progress`() {
        val hidden = item(2, read = true).copy(
            chapter = item(2, read = true).chapter.copy(bookmark = true, lastPageRead = 17),
        )
        val initial = state(listOf(item(1), hidden, item(3)))
        assertEquals(listOf(1L, 3L), initial.processedChapters.map { it.id })

        val selected = selection.toggle(initial, initial.processedChapters.first(), true, fromLongPress = true)

        assertEquals(listOf(1L, 2L, 3L), selected.chapters.map { it.id })
        assertEquals(hidden, selected.chapters[1])
        assertTrue(selected.chapters.first().selected)
        assertEquals(setOf(1L), selectedIds)
        assertFalse(initial.chapters.first().selected)
        assertEquals(
            listOf(1L, 2L, 3L),
            selected.copy(manga = selected.manga.copy(chapterFlags = 0)).processedChapters.map {
                it.id
            },
        )
    }

    @Test
    fun `long press range follows visible order without selecting or dropping hidden chapters`() {
        val hidden = item(2, read = true)
        val initial = state(listOf(item(1), hidden, item(3), item(4)))
        val first = selection.toggle(initial, initial.processedChapters.first(), true, fromLongPress = true)

        val ranged = selection.toggle(first, first.processedChapters.last(), true, fromLongPress = true)

        assertEquals(listOf(1L, 2L, 3L, 4L), ranged.chapters.map { it.id })
        assertEquals(setOf(1L, 3L, 4L), ranged.chapters.filter { it.selected }.map { it.id }.toSet())
        assertEquals(setOf(1L, 3L, 4L), selectedIds)
        assertEquals(hidden, ranged.chapters[1])

        val deselected = selection.toggle(ranged, ranged.processedChapters[1], false)
        assertEquals(setOf(1L, 4L), selectedIds)
        assertFalse(deselected.chapters.first { it.id == 3L }.selected)
        assertEquals(hidden, deselected.chapters[1])
    }

    @Test
    fun `filtered out selection anchor cannot produce stale range indices`() {
        val initial = state(listOf(item(1), item(2), item(3)))
        val first = selection.toggle(initial, initial.processedChapters.first(), true, fromLongPress = true)
        val filtered = first.copy(
            chapters = first.chapters.map { if (it.id == 1L) it.copy(chapter = it.chapter.copy(read = true)) else it },
        )

        val next = selection.toggle(filtered, filtered.processedChapters.last(), true, fromLongPress = true)

        assertEquals(3, next.chapters.size)
        assertEquals(setOf(1L, 3L), selectedIds)
        assertTrue(next.chapters.first().selected)
        assertFalse(next.chapters[1].selected)
        assertTrue(next.chapters.last().selected)
    }

    @Test
    fun `stale click on hidden chapter leaves complete state unchanged`() {
        val initial = state(listOf(item(1), item(2, read = true)))
        assertSame(initial, selection.toggle(initial, initial.chapters.last(), true))
        assertTrue(selectedIds.isEmpty())
    }

    private fun item(id: Long, read: Boolean = false) = ChapterList.Item(
        chapter = Chapter.create().copy(id = id, mangaId = 100, sourceOrder = id, read = read),
        downloadState = Download.State.NOT_DOWNLOADED,
        downloadProgress = 0,
    )

    private fun state(chapters: List<ChapterList.Item>) = MangaViewModel.State.Success(
        manga = Manga.create().copy(id = 100, source = 123, chapterFlags = Manga.CHAPTER_SHOW_UNREAD),
        source = mockk(),
        isFromSource = false,
        chapters = chapters,
        availableScanlators = emptySet(),
        excludedScanlators = emptySet(),
    )
}
