package eu.kanade.tachiyomi.ui.browse

import androidx.lifecycle.ViewModelStore
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchViewModel
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchViewModel
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SourceFilter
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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
    private val store = ViewModelStore()
    private var globalModelId = 0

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
    fun `simultaneous source completions preserve both results`() {
        val arrivals = CountDownLatch(2)
        val sortCalls = AtomicInteger()
        val first = source(1)
        val second = source(2)
        val model = model { items ->
            // Force both writers to derive their first sorted result before either commits it.
            if (items.values.any { it is SearchItemResult.Success } && sortCalls.incrementAndGet() <= 2) {
                arrivals.countDown()
                check(arrivals.await(5, TimeUnit.SECONDS))
            }
            compareBy { it.id }
        }
        model.seed(mapOf(first to SearchItemResult.Loading, second to SearchItemResult.Loading))
        val updateItem = SearchViewModel::class.java.getDeclaredMethod(
            "updateItem",
            Source::class.java,
            SearchItemResult::class.java,
        ).apply { isAccessible = true }
        val executor = Executors.newFixedThreadPool(2)
        try {
            val result = SearchItemResult.Success(emptyList())
            val tasks = listOf(first, second).map { source ->
                executor.submit { updateItem.invoke(model, source, result) }
            }
            tasks.forEach { it.get(10, TimeUnit.SECONDS) }
            assertEquals(2, model.state.value.progress)
            assertTrue(model.state.value.items.values.all { it is SearchItemResult.Success })
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `forced search retries failed sources and refreshes successful results for the same query`() = runBlocking {
        val calls = AtomicInteger()
        val source = source(1L)
        every { source.getFilterList() } answers { FilterList() }
        coEvery { source.getSearchManga(1, "same query", any()) } answers {
            val request = calls.incrementAndGet()
            if (request == 1) error("offline")
            MangasPage(
                listOf(
                    SManga.create().apply {
                        url = "result-$request"
                        title = url
                    },
                ),
                hasNextPage = false,
            )
        }
        val manager = mockk<SourceManager> { coEvery { getAll() } returns listOf(source) }
        val networkToLocal = mockk<NetworkToLocalManga>()
        coEvery { networkToLocal.invoke(any<List<Manga>>()) } answers { firstArg<List<Manga>>() }
        val preferences = preferences()
        val model = GlobalSearchViewModel("", null, preferences, manager, networkToLocal, mockk(), preferences)
            .also { store.put("refresh", it) }
        model.updateSearchQuery("same query")
        model.search()
        withTimeout(5_000) { model.state.first { it.items[source] is SearchItemResult.Error } }
        model.search()
        assertEquals(1, calls.get())

        for (request in 2..3) {
            model.search(forceRefresh = true)
            withTimeout(5_000) {
                model.state.first {
                    (it.items[source] as? SearchItemResult.Success)?.result?.singleOrNull()?.url == "result-$request"
                }
            }
            assertEquals(request, calls.get())
        }
    }

    @Test
    fun `browse shows Chinese sources on English devices and keeps failures isolated`() = runBlocking {
        val jm = source(1L)
        val pica = source(2L)
        val multi = source(3L)
        val hidden = source(4L)
        every { jm.language } returns "zh"
        every { pica.language } returns "zh"
        every { multi.language } returns "mul"
        coEvery { jm.getPopularManga(1) } returns MangasPage(emptyList(), false)
        coEvery { pica.getPopularManga(1) } throws IllegalStateException("Sign in required")
        coEvery { multi.getPopularManga(1) } returns MangasPage(emptyList(), false)
        val sources = listOf(source(0L), pica, multi, hidden, jm)
        val manager = mockk<SourceManager> { coEvery { getAll() } returns sources }
        val preferences = preferences()
        every { preferences.enabledLanguages.get() } returns setOf("en", "mul")
        every { preferences.pinnedSources.get() } returns setOf("3")
        every { preferences.disabledSources.get() } returns setOf("4")
        every { preferences.pinnedSources.changes() } returns emptyFlow()
        every { preferences.disabledSources.changes() } returns emptyFlow()
        val networkToLocal = mockk<NetworkToLocalManga>()
        coEvery { networkToLocal.invoke(any<List<Manga>>()) } answers { firstArg<List<Manga>>() }
        val model = BrowseViewModel(manager, preferences, networkToLocal, mockk())
            .also { store.put("browse", it) }
        val items = withTimeout(5_000) { model.state.first { !it.isLoading }.items }
        assertEquals(listOf(multi, jm, pica), items.keys.toList())
        assertTrue(items[jm] is SearchItemResult.Success)
        assertTrue(items[pica] is SearchItemResult.Error)
        assertTrue(items[multi] is SearchItemResult.Success)
    }

    @Test
    fun `no pinned sources still searches all enabled sources by default`() = runBlocking {
        val manager = mockk<SourceManager> { coEvery { getAll() } returns listOf(source(1L), source(2L)) }
        val preferences = preferences()
        every { preferences.disabledSources.get() } returns setOf("1")
        val model = globalModel(null, preferences, manager)
        assertEquals(listOf(2L), model.getEnabledSources().map { it.id })
    }

    @Test
    fun `intent source ID honors pinned and disabled filters independently of the device language`() = runBlocking {
        val first = source(1L)
        val second = source(2L)
        val manager = mockk<SourceManager> { coEvery { getAll() } returns listOf(first, second) }
        val preferences = preferences()
        every { preferences.pinnedSources.get() } returns setOf("1")
        val model = globalModel("2", preferences, manager)
        assertEquals(listOf(2L), model.getEnabledSources().map { it.id })

        model.setSourceFilter(SourceFilter.PinnedOnly)
        assertTrue(model.getEnabledSources().isEmpty())

        every { preferences.disabledSources.get() } returns setOf("2")
        assertTrue(globalModel("2", preferences, manager).getEnabledSources().isEmpty())
        every { preferences.disabledSources.get() } returns emptySet()
        every { preferences.enabledLanguages.get() } returns setOf("other-language")
        assertEquals(listOf(2L), globalModel("2", preferences, manager).getEnabledSources().map { it.id })
    }

    @Test
    fun `unknown package and source ID never fall back to searching all sources`() = runBlocking {
        val manager = mockk<SourceManager> { coEvery { getAll() } returns listOf(source(1L), source(2L)) }
        val preferences = preferences()
        assertTrue(globalModel("eu.kanade.extension.unknown", preferences, manager).getEnabledSources().isEmpty())
        assertTrue(globalModel("999", preferences, manager).getEnabledSources().isEmpty())
        assertEquals(2, globalModel(null, preferences, manager).getEnabledSources().size)
    }

    private fun source(sourceId: Long): Source = mockk(relaxed = true) {
        every { id } returns sourceId
        every { name } returns "Source $sourceId"
        every { language } returns "en"
    }

    private fun model(comparator: (Map<Source, SearchItemResult>) -> Comparator<Source>): TestSearchViewModel {
        return TestSearchViewModel(preferences(), comparator).also { store.put("search", it) }
    }

    private fun preferences(): SourcePreferences = mockk(relaxed = true) {
        every { enabledLanguages.get() } returns setOf("en")
        every { disabledSources.get() } returns emptySet()
        every { pinnedSources.get() } returns emptySet()
        every { globalSearchFilterState.changes() } returns emptyFlow()
    }

    private fun globalModel(
        filter: String?,
        preferences: SourcePreferences,
        manager: SourceManager,
    ): GlobalSearchViewModel = GlobalSearchViewModel(
        initialQuery = "",
        initialExtensionFilter = filter,
        sourcePreferences = preferences,
        sourceManager = manager,
        networkToLocalManga = mockk(),
        getManga = mockk(),
        preferences = preferences,
    ).also { store.put("global-${globalModelId++}", it) }

    private class TestSearchViewModel(
        preferences: SourcePreferences,
        override val sortComparator: (Map<Source, SearchItemResult>) -> Comparator<Source>,
    ) : SearchViewModel(
        sourcePreferences = preferences,
        sourceManager = mockk(),
        networkToLocalManga = mockk(),
        getManga = mockk(),
        preferences = preferences,
    ) {
        fun seed(items: Map<Source, SearchItemResult>) {
            updateState { it.copy(items = items) }
        }
    }
}
