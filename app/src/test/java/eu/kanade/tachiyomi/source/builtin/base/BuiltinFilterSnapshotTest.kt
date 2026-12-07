package eu.kanade.tachiyomi.source.builtin.base

import eu.kanade.tachiyomi.source.builtin.cosplaytele.CosplayteleSource
import eu.kanade.tachiyomi.source.builtin.picacg.PicacgSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Test

class BuiltinFilterSnapshotTest {
    @Test
    fun `PicACG snapshots rebuild dynamic category children with their concrete types`() {
        // Call only filter factories, without starting the source's network initialization.
        val source = mockk<PicacgSource>()
        every { source.getFilterList() } answers { callOriginal() }
        every { source.snapshotFilters(any()) } answers { callOriginal() }
        val categories = PicacgSource.CategoryFilterGroup(listOf("API category A", "API category B"))
        (categories.state[1] as Filter.CheckBox).state = true
        val draft = FilterList(source.getFilterList()[0], categories)
        val snapshot = source.snapshotFilters(draft)
        val copied = snapshot[1] as PicacgSource.CategoryFilterGroup

        assertEquals(listOf("API category A", "API category B"), copied.state.map { it.name })
        assertEquals(true, (copied.state[1] as Filter.CheckBox).state)
        assertEquals(categories.state[1].javaClass, copied.state[1].javaClass)
        assertNotSame(categories.state[1], copied.state[1])
        (categories.state[1] as Filter.CheckBox).state = false
        assertEquals(true, (copied.state[1] as Filter.CheckBox).state)
    }

    @Test
    fun `CT snapshots preserve dynamic category slugs and independent selection`() {
        val source = mockk<CosplayteleSource>()
        every { source.getFilterList() } answers { callOriginal() }
        every { source.snapshotFilters(any()) } answers { callOriginal() }
        val category = CosplayteleSource.CategoryFilter(
            listOf("All" to "", "API A" to "api-a", "API B" to "api-b"),
        ).apply { state = 2 }
        val draft = FilterList(source.getFilterList()[0], category)
        val copied = source.snapshotFilters(draft)[1] as CosplayteleSource.CategoryFilter

        assertEquals("api-b", copied.selectedSlug())
        assertEquals(listOf("All", "API A", "API B"), copied.values.toList())
        assertNotSame(category.values, copied.values)
        category.state = 1
        assertEquals("api-b", copied.selectedSlug())
        assertEquals("api-a", category.selectedSlug())
    }
}
