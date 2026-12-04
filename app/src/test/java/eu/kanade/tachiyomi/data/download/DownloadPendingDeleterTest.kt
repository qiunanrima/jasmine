package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.content.SharedPreferences
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import java.io.IOException

class DownloadPendingDeleterTest {
    private val values = mutableMapOf<String, String>()
    private val editor = mockk<SharedPreferences.Editor>(relaxed = true) {
        every { putString(any(), any()) } answers {
            values[firstArg()] = secondArg()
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
    private val context = mockk<Context> {
        every { getSharedPreferences(any(), any()) } returns preferences
    }
    private val repository = mockk<ChapterRepository>()
    private val manga = Manga.create().copy(id = 10)
    private val chapter = Chapter.create().copy(id = 20, mangaId = manga.id)

    @Test
    fun `pending deletion uses current bookmark and read state after persistence`() = runTest {
        DownloadPendingDeleter(context, Json, repository).addChapters(listOf(chapter), manga)
        val current = chapter.copy(bookmark = true, read = true)
        coEvery { repository.getChapterById(chapter.id) } returns current

        val restored = DownloadPendingDeleter(context, Json, repository).getPendingChapters()

        assertEquals(listOf(current), restored.values.single())
        assertTrue(values.isEmpty())
    }

    @Test
    fun `missing database chapter is skipped rather than deleting with default protections`() = runTest {
        val deleter = DownloadPendingDeleter(context, Json, repository)
        deleter.addChapters(listOf(chapter), manga)
        coEvery { repository.getChapterById(chapter.id) } returns null

        assertTrue(deleter.getPendingChapters().values.single().isEmpty())
    }

    @Test
    fun `database failure preserves the entire snapshot for retry`() = runTest {
        val deleter = DownloadPendingDeleter(context, Json, repository)
        val second = chapter.copy(id = 21)
        deleter.addChapters(listOf(chapter, second), manga)
        coEvery { repository.getChapterById(chapter.id) } returns chapter
        coEvery { repository.getChapterById(second.id) } throws IOException("database unavailable")

        assertTrue(deleter.getPendingChapters().isEmpty())
        coEvery { repository.getChapterById(second.id) } returns second
        assertEquals(listOf(chapter, second), deleter.getPendingChapters().values.single())
        assertTrue(values.isEmpty())
    }

    @Test
    fun `cancellation preserves queue and additions during lookup survive acknowledgement`() = runTest {
        val deleter = DownloadPendingDeleter(context, Json, repository)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        deleter.addChapters(listOf(chapter), manga)
        coEvery { repository.getChapterById(chapter.id) } coAnswers {
            entered.complete(Unit)
            release.await()
            chapter
        }
        val drain = async(start = CoroutineStart.UNDISPATCHED) { deleter.getPendingChapters() }
        entered.await()
        val second = chapter.copy(id = 21)
        deleter.addChapters(listOf(second), manga)
        drain.cancelAndJoin()

        coEvery { repository.getChapterById(chapter.id) } returns chapter
        coEvery { repository.getChapterById(second.id) } returns second
        assertEquals(listOf(chapter, second), deleter.getPendingChapters().values.single())
    }

    @Test
    fun `successful lookup only acknowledges its snapshot`() = runTest {
        val deleter = DownloadPendingDeleter(context, Json, repository)
        deleter.addChapters(listOf(chapter), manga)
        val second = chapter.copy(id = 21)
        coEvery { repository.getChapterById(chapter.id) } coAnswers {
            deleter.addChapters(listOf(second), manga)
            chapter
        }
        coEvery { repository.getChapterById(second.id) } returns second

        assertEquals(listOf(chapter), deleter.getPendingChapters().values.single())
        assertEquals(listOf(second), deleter.getPendingChapters().values.single())
        assertTrue(values.isEmpty())
    }
}
