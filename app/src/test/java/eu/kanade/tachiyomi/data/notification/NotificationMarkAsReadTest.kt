package eu.kanade.tachiyomi.data.notification

import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.objenesis.ObjenesisStd
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import java.io.IOException

class NotificationMarkAsReadTest {
    private val manga = Manga.create().copy(id = 10, source = 100)
    private val chapter = Chapter.create().copy(id = 20, mangaId = manga.id, url = "chapter", bookmark = true)
    private val repository = mockk<ChapterRepository>()
    private val downloads = mockk<DownloadManager>(relaxed = true)
    private val preferences = mockk<DownloadPreferences> {
        every { removeAfterMarkedAsRead.get() } returns true
    }
    private val source = mockk<Source>()

    // Bypass the Android receiver constructor while running the real suspend method without a spy.
    private val receiver = ObjenesisStd().newInstance(NotificationReceiver::class.java).also { receiver ->
        mapOf(
            "getChapter" to mockk<GetChapter> { coEvery { await(chapter.url, manga.id) } returns chapter },
            "getManga" to mockk<GetManga> { coEvery { await(manga.id) } returns manga },
            "chapterRepository" to repository,
            "downloadManager" to downloads,
            "downloadPreferences" to preferences,
            "sourceManager" to mockk<SourceManager> { coEvery { get(manga.source) } returns source },
        ).forEach { (name, value) ->
            NotificationReceiver::class.java.getDeclaredField(name).apply { isAccessible = true }.set(receiver, value)
        }
    }

    @Test
    fun `deletion waits for successful commit and uses read copies retaining bookmarks`() = runTest {
        val entered = CompletableDeferred<Unit>()
        val committed = CompletableDeferred<Unit>()
        coEvery { repository.updateAll(match { it.single().id == chapter.id && it.single().read == true }) } coAnswers {
            entered.complete(Unit)
            committed.await()
        }
        val marking = async(start = CoroutineStart.UNDISPATCHED) {
            receiver.markAsRead(arrayOf(chapter.url), manga.id)
        }
        entered.await()
        assertFalse(marking.isCompleted)
        coVerify(exactly = 0) { downloads.deleteChapters(any(), any(), any()) }

        committed.complete(Unit)
        marking.await()

        coVerify(exactly = 1) { downloads.deleteChapters(listOf(chapter.copy(read = true)), manga, source) }
        assertEquals(false, chapter.read)
    }

    @Test
    fun `failed persistence never starts deletion`() = runTest {
        coEvery { repository.updateAll(any()) } throws IOException("commit failed")
        try {
            receiver.markAsRead(arrayOf(chapter.url), manga.id)
            throw AssertionError("Expected persistence failure")
        } catch (_: IOException) {
            coVerify(exactly = 0) { downloads.deleteChapters(any(), any(), any()) }
        }
    }

    @Test
    fun `disabled automatic deletion still commits only the read flag`() = runTest {
        every { preferences.removeAfterMarkedAsRead.get() } returns false
        coEvery { repository.updateAll(match { it.single().id == chapter.id && it.single().read == true }) } returns
            Unit

        receiver.markAsRead(arrayOf(chapter.url), manga.id)

        coVerify(exactly = 0) { downloads.deleteChapters(any(), any(), any()) }
    }
}
