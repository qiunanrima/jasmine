package eu.kanade.tachiyomi.ui.browse

import androidx.lifecycle.ViewModelStore
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.builtin.base.AlignedSourceCategory
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.source.service.SourceManager

@OptIn(ExperimentalCoroutinesApi::class)
class BrowseFilterSnapshotTest {
    private val store = ViewModelStore()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterEach
    fun tearDown() {
        store.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `editing and reapplying a draft cannot change filters retained by older pagers`() = runBlocking {
        val model = model()
        val draft = model.state.value.filters
        model.search(query = "query", filters = draft)
        val firstRequest = model.state.value.listing

        text(draft).state = "new author"
        option(draft).state = true
        model.setFilters(draft)

        assertSame(firstRequest, model.state.value.listing)
        assertEquals("", text(firstRequest.filters).state)
        assertEquals(false, option(firstRequest.filters).state)

        model.search(filters = draft)
        val secondRequest = model.state.value.listing
        assertEquals("new author", text(secondRequest.filters).state)
        assertEquals(true, option(secondRequest.filters).state)
        assertEquals(TextFilter::class.java, secondRequest.filters[0].javaClass)
        assertEquals(CategoryGroup::class.java, secondRequest.filters[1].javaClass)
        assertNotSame(option(draft), option(secondRequest.filters))

        text(draft).state = "unapplied edit"
        option(draft).state = false
        assertEquals("new author", text(secondRequest.filters).state)
        assertEquals(true, option(secondRequest.filters).state)
        assertEquals("", text(firstRequest.filters).state)
    }

    @Test
    fun `category selection keeps cached category request and editor independent`() = runBlocking {
        val model = model()
        val category = AlignedSourceCategory("Genre", filters().also { option(it).state = true })
        model.selectCategory(category)
        val request = model.state.value.listing.filters
        option(model.state.value.filters).state = false

        assertEquals(true, option(request).state)
        assertEquals(true, option(category.filters).state)
        model.selectCategory(category)
        assertEquals(true, option(model.state.value.filters).state)
        assertNotSame(request, model.state.value.listing.filters)
    }

    @Test
    fun `genre search keeps its editor independent from its applied request`() = runBlocking {
        val model = model()
        model.searchGenre("Genre")
        val request = model.state.value.listing.filters
        option(model.state.value.filters).state = false
        assertEquals(true, option(request).state)
    }

    private suspend fun model(): BrowseSourceViewModel {
        val source = mockk<Source> {
            every { id } returns 1L
            every { getFilterList() } answers { filters() }
        }
        val manager = mockk<SourceManager> { coEvery { getOrStub(1L) } returns source }
        val preferences = mockk<SourcePreferences>(relaxed = true) {
            every { sourceDisplayMode.get() } returns LibraryDisplayMode.ComfortableGrid
            every { sourceDisplayMode.changes() } returns emptyFlow()
            every { hideInLibraryItems.get() } returns false
        }
        val incognito = mockk<GetIncognitoState> { coEvery { await(1L) } returns true }
        val model = BrowseSourceViewModel(
            sourceId = 1L,
            listingQuery = null,
            sourceManager = manager,
            sourcePreferences = preferences,
            libraryPreferences = mockk(),
            coverCache = mockk(),
            getRemoteManga = mockk(),
            getDuplicateLibraryManga = mockk(),
            getCategories = mockk(),
            setMangaCategories = mockk(),
            setMangaDefaultChapterFlags = mockk(),
            getManga = mockk(),
            updateManga = mockk(),
            addTracks = mockk(),
            getIncognitoState = incognito,
        )
        store.put("browse", model)
        withTimeout(5_000) { model.state.first { it.source != null } }
        return model
    }

    private fun filters() = FilterList(TextFilter(), CategoryGroup())
    private fun text(filters: FilterList) = filters[0] as TextFilter
    private fun option(filters: FilterList) = (filters[1] as CategoryGroup).state.single()
    private class TextFilter : Filter.Text("Author")
    private class CategoryGroup : Filter.Group<CategoryOption>("Categories", listOf(CategoryOption()))
    private class CategoryOption : Filter.CheckBox("Genre")
}
