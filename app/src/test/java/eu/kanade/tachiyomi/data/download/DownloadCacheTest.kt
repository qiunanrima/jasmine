package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.online.HttpSource
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class DownloadCacheTest {
    @TempDir
    lateinit var cacheDirectory: File

    @Test
    fun `invalidating active indexing waits for cancellation and immediately rebuilds`() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val firstCancelled = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val finishSecond = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val sourceManager = mockk<SourceManager> {
            coEvery { getOnlineSources() } coAnswers {
                if (calls.incrementAndGet() == 1) {
                    firstStarted.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        firstCancelled.complete(Unit)
                    }
                } else {
                    secondStarted.complete(Unit)
                    finishSecond.await()
                    emptyList()
                }
            }
            coEvery { getStubSources() } returns emptyList()
        }
        val context = mockk<Context> { every { cacheDir } returns cacheDirectory }
        val storageManager = mockk<StorageManager> {
            every { getDownloadsDirectory() } returns null
            every { changes } returns MutableSharedFlow<Unit>()
        }
        val cache =
            DownloadCache(
                CoroutineScope(kotlinx.coroutines.Dispatchers.IO),
                context,
                mockk(),
                sourceManager,
                storageManager,
            )
        try {
            withTimeout(5_000) {
                val _ = cache.getTotalDownloadCount()
                firstStarted.await()
                cache.invalidateCache()
                secondStarted.await()

                assertTrue(firstCancelled.isCompleted)
                assertEquals(null, cache.field("lastRenew"))
                finishSecond.complete(Unit)
                (cache.field("renewalJob") as Job).join()
                assertTrue(cache.field("lastRenew") is kotlin.time.Instant)
                val _ = cache.getTotalDownloadCount()
                assertEquals(2, calls.get())
            }
        } finally {
            (cache.field("scope") as CoroutineScope).cancel()
        }
    }

    private fun DownloadCache.field(name: String): Any? =
        DownloadCache::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this)

    @Test
    fun `null provider query at any scan level retains valid cache and allows immediate retry`() = runBlocking {
        for (failedLevel in listOf("root", "source", "manga", "unavailable root")) {
            val directory = File(cacheDirectory, failedLevel).apply { mkdirs() }
            val uri = mockk<Uri>()
            every { uri.toString() } returns "content://downloads/$failedLevel"
            val chapter = mockk<UniFile> {
                every { name } returns "Chapter"
                every { isDirectory } returns true
            }
            val manga = mockk<UniFile> {
                every { name } returns "Manga"
                every { isDirectory } returns true
                every { this@mockk.uri } returns uri
                every { listFiles() } returns arrayOf(chapter)
            }
            val source = mockk<UniFile> {
                every { name } returns "Source"
                every { isDirectory } returns true
                every { this@mockk.uri } returns uri
                every { listFiles() } returns arrayOf(manga)
            }
            val root = mockk<UniFile> {
                every { this@mockk.uri } returns uri
                every { listFiles() } returns arrayOf(source)
            }
            val onlineSource = mockk<HttpSource> { every { id } returns 100 }
            val sources = mockk<SourceManager> {
                coEvery { getOnlineSources() } returns listOf(onlineSource)
                coEvery { getStubSources() } returns emptyList()
            }
            val provider = mockk<DownloadProvider> { every { getSourceDirName(onlineSource) } returns "Source" }
            val context = mockk<Context> { every { cacheDir } returns directory }
            val storage = mockk<StorageManager> {
                every { getDownloadsDirectory() } returns root
                every { changes } returns MutableSharedFlow<Unit>()
            }
            val cache =
                DownloadCache(CoroutineScope(kotlinx.coroutines.Dispatchers.IO), context, provider, sources, storage)
            try {
                val _ = cache.getTotalDownloadCount()
                withTimeout(5_000) { (cache.field("renewalJob") as Job).join() }
                withTimeout(5_000) { (cache.field("updateDiskCacheJob") as Job).join() }
                assertEquals(1, cache.getTotalDownloadCount())
                val originalRoot = cache.field("rootDownloadsDir")
                val originalDisk = File(directory, "dl_index_cache_v3").readBytes()
                val failedDirectory = when (failedLevel) {
                    "root" -> root
                    "source" -> source
                    else -> manga
                }
                if (failedLevel == "unavailable root") {
                    every { storage.getDownloadsDirectory() } returns null
                } else {
                    every { failedDirectory.listFiles() } returns null
                }
                DownloadCache::class.java.getDeclaredField("lastRenew").apply { isAccessible = true }.set(cache, null)

                assertEquals(1, cache.getTotalDownloadCount())
                withTimeout(5_000) { (cache.field("renewalJob") as Job).join() }
                assertSame(originalRoot, cache.field("rootDownloadsDir"))
                assertEquals(true, cache.field("cacheValid"))
                assertEquals(null, cache.field("lastRenew"))
                withTimeout(5_000) { (cache.field("updateDiskCacheJob") as Job).join() }
                assertArrayEquals(originalDisk, File(directory, "dl_index_cache_v3").readBytes())

                if (failedLevel == "unavailable root") {
                    every { storage.getDownloadsDirectory() } returns root
                } else {
                    every { failedDirectory.listFiles() } returns when (failedLevel) {
                        "root" -> arrayOf(source)
                        "source" -> arrayOf(manga)
                        else -> arrayOf(chapter)
                    }
                }
                assertEquals(1, cache.getTotalDownloadCount())
                withTimeout(5_000) { (cache.field("renewalJob") as Job).join() }
                assertTrue(cache.field("lastRenew") is kotlin.time.Instant)
                assertEquals(1, cache.getTotalDownloadCount())

                // A successful empty query must still replace the previous cache.
                every { root.listFiles() } returns emptyArray()
                DownloadCache::class.java.getDeclaredField("lastRenew").apply { isAccessible = true }.set(cache, null)
                val _ = cache.getTotalDownloadCount()
                withTimeout(5_000) { (cache.field("renewalJob") as Job).join() }
                assertEquals(0, cache.getTotalDownloadCount())
            } finally {
                (cache.field("scope") as CoroutineScope).cancel()
            }
        }
    }

    @Test
    fun `invalidation prevents pending disk writer and start notification from restoring stale cache`() = runBlocking {
        val rebuilding = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val sources = mockk<SourceManager> {
            coEvery { getOnlineSources() } coAnswers {
                if (calls.incrementAndGet() > 1) {
                    rebuilding.complete(Unit)
                    finish.await()
                }
                emptyList()
            }
            coEvery { getStubSources() } returns emptyList()
        }
        val context = mockk<Context> { every { cacheDir } returns cacheDirectory }
        val storage = mockk<StorageManager> {
            every { getDownloadsDirectory() } returns null
            every { changes } returns MutableSharedFlow<Unit>()
        }
        val cache = DownloadCache(CoroutineScope(kotlinx.coroutines.Dispatchers.IO), context, mockk(), sources, storage)
        try {
            val _ = cache.getTotalDownloadCount()
            withTimeout(5_000) { (cache.field("renewalJob") as Job).join() }
            val pendingWrite = cache.field("updateDiskCacheJob") as Job
            cache.invalidateCache()
            withTimeout(5_000) { rebuilding.await() }
            withTimeout(5_000) { pendingWrite.join() }
            // Longer than the production disk-write debounce, while the new scan remains suspended.
            delay(1_200)
            assertFalse(File(cacheDirectory, "dl_index_cache_v3").exists())
            assertEquals(null, cache.field("lastRenew"))
            finish.complete(Unit)
            withTimeout(5_000) { (cache.field("renewalJob") as Job).join() }
            withTimeout(5_000) { (cache.field("updateDiskCacheJob") as Job).join() }
            assertTrue(File(cacheDirectory, "dl_index_cache_v3").exists())
        } finally {
            (cache.field("scope") as CoroutineScope).cancel()
        }
    }

    @Test
    fun `repeated invalidation waits for noncancellable old scan without committing old generation`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val sources = mockk<SourceManager> {
            coEvery { getOnlineSources() } coAnswers {
                if (calls.incrementAndGet() == 1) {
                    entered.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                }
                emptyList()
            }
            coEvery { getStubSources() } returns emptyList()
        }
        val context = mockk<Context> { every { cacheDir } returns cacheDirectory }
        val storage = mockk<StorageManager> {
            every { getDownloadsDirectory() } returns null
            every { changes } returns MutableSharedFlow<Unit>()
        }
        val cache = DownloadCache(CoroutineScope(kotlinx.coroutines.Dispatchers.IO), context, mockk(), sources, storage)
        try {
            val _ = cache.getTotalDownloadCount()
            withTimeout(5_000) { entered.await() }
            val first = cache.field("renewalJob") as Job
            cache.invalidateCache()
            cache.invalidateCache()
            assertEquals(null, cache.field("lastRenew"))
            release.complete(Unit)
            withTimeout(5_000) { first.join() }
            withTimeout(5_000) { (cache.field("renewalJob") as Job).join() }
            assertTrue(cache.field("lastRenew") is kotlin.time.Instant)
            assertEquals(2, calls.get())
        } finally {
            release.complete(Unit)
            (cache.field("scope") as CoroutineScope).cancel()
        }
    }
}
