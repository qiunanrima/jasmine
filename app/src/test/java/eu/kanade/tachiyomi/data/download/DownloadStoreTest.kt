package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.content.SharedPreferences
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.online.HttpSource
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import java.io.IOException

class DownloadStoreTest {
    private val values = mutableMapOf<String, String>()
    private val editor = mockk<SharedPreferences.Editor>(relaxed = true) {
        every { putString(any(), any()) } answers {
            values[firstArg()] = secondArg()
            this@mockk
        }
        every { remove(any()) } answers {
            values.remove(firstArg<String>())
            this@mockk
        }
        every { clear() } answers {
            values.clear()
            this@mockk
        }
    }
    private val preferences = mockk<SharedPreferences> {
        every { all } answers { values.toMap() }
        every { getString(any(), any()) } answers { values[firstArg()] }
        every { edit() } returns editor
    }
    private val context = mockk<Context> { every { getSharedPreferences(any(), any()) } returns preferences }
    private val source = mockk<HttpSource>()
    private val manga = Manga.create().copy(id = 10, source = 100)
    private val chapter = Chapter.create().copy(id = 20, mangaId = manga.id)
    private val second = chapter.copy(id = 21)
    private val getManga = mockk<GetManga> { coEvery { await(manga.id) } returns manga }
    private val getChapter = mockk<GetChapter> {
        coEvery { await(chapter.id) } returns chapter
        coEvery { await(second.id) } returns second
    }
    private val sources = mockk<SourceManager> { coEvery { get(manga.source) } returns source }
    private fun store() = DownloadStore(context, sources, Json, getManga, getChapter)
    private fun download(chapter: Chapter) = Download(source, manga, chapter)

    @Test
    fun `download added during restore stays persisted before restored queue is readded`() = runTest {
        val store = store()
        store.addAll(listOf(download(chapter)))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { getChapter.await(chapter.id) } coAnswers {
            entered.complete(Unit)
            release.await()
            chapter
        }
        val restoring = async(start = CoroutineStart.UNDISPATCHED) { store.restore() }
        entered.await()
        store.addAll(listOf(download(second)))
        release.complete(Unit)
        val restored = restoring.await()

        assertEquals(setOf("20", "21"), values.keys)
        verify(exactly = 0) { editor.clear() }
        store.addAll(restored)
        assertEquals(listOf(chapter, second), store().restore().map { it.chapter })
    }

    @Test
    fun `lookup failure and cancellation retain both old and newly added records`() = runTest {
        val store = store()
        store.addAll(listOf(download(chapter)))
        val entered = CompletableDeferred<Unit>()
        coEvery { getChapter.await(chapter.id) } coAnswers {
            entered.complete(Unit)
            CompletableDeferred<Unit>().await()
            chapter
        }
        val restoring = async(start = CoroutineStart.UNDISPATCHED) { store.restore() }
        entered.await()
        store.addAll(listOf(download(second)))
        restoring.cancelAndJoin()
        assertEquals(setOf("20", "21"), values.keys)

        coEvery { getChapter.await(chapter.id) } throws IOException("unavailable")
        try {
            val _ = store.restore()
            throw AssertionError("Expected lookup failure")
        } catch (_: IOException) {
            assertEquals(setOf("20", "21"), values.keys)
        }
    }

    @Test
    fun `invalid snapshot cleanup preserves a new download written during lookup`() = runTest {
        val store = store()
        store.addAll(listOf(download(chapter)))
        values["broken"] = "invalid json"
        coEvery { getChapter.await(chapter.id) } coAnswers {
            store.addAll(listOf(download(second)))
            null
        }

        assertTrue(store.restore().isEmpty())
        assertEquals(setOf("21"), values.keys)
    }

    @Test
    fun `removed record is not returned after suspended lookup`() = runTest {
        val store = store()
        store.addAll(listOf(download(chapter)))
        coEvery { getChapter.await(chapter.id) } coAnswers {
            store.remove(download(chapter))
            chapter
        }

        assertTrue(store.restore().isEmpty())
        assertTrue(values.isEmpty())
    }
}
