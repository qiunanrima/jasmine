package eu.kanade.tachiyomi.data.download

import android.content.Context
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Contextual
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.coroutineContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Cache where we dump the downloads directory from the filesystem. This class is needed because
 * directory checking is expensive and it slows down the app. The cache is invalidated by the time
 * defined in [renewInterval] as we don't have any control over the filesystem and the user can
 * delete the folders at any time without the app noticing.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadCache(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val context: Context,
    private val provider: DownloadProvider,
    private val sourceManager: SourceManager,
    private val storageManager: StorageManager,
) {

    private val _changes: Channel<Unit> = Channel(Channel.UNLIMITED)
    val changes = _changes.receiveAsFlow()
        .onStart { emit(Unit) }
        .shareIn(scope, SharingStarted.Lazily, 1)

    /**
     * The interval after which this cache should be invalidated. 1 hour shouldn't cause major
     * issues, as the cache is only used for UI feedback.
     */
    private val renewInterval = 1.hours

    /**
     * The last time the cache was refreshed, or null when it has to be.
     */
    private var lastRenew: Instant? = null
    private var renewalJob: Job? = null
    private val initJob: Job
    private val renewalLock = Any()
    private val renewalJobs = mutableSetOf<Job>()
    private var cacheGeneration = 0L
    private var cacheValid = false

    private val _isInitializing = MutableStateFlow(false)
    val isInitializing = _isInitializing
        .debounce(1.seconds) // Don't notify if it finishes quickly enough
        .stateIn(scope, SharingStarted.WhileSubscribed(), false)

    private val diskCacheFile: File
        get() = File(context.cacheDir, "dl_index_cache_v3")

    private val protoBuf = ProtoBuf {
        serializersModule = SerializersModule {
            // Registered as non-null, but decodes an unresolvable uri to null so only that dir is dropped
            @Suppress("UNCHECKED_CAST")
            contextual(UniFile::class, UniFileAsStringSerializer(context) as KSerializer<UniFile>)
        }
    }

    private val rootDownloadsDirMutex = Mutex()

    @Volatile
    private var rootDownloadsDir = RootDirectory(null)

    init {
        // Attempt to read cache file
        val generation = cacheGeneration
        initJob = scope.launch(Dispatchers.IO) {
            rootDownloadsDirMutex.withLock {
                try {
                    if (diskCacheFile.exists()) {
                        val diskCache = protoBuf.decodeFromByteArray<RootDirectory>(diskCacheFile.readBytes())
                        val activeUri = storageManager.getDownloadsDirectory()?.uri
                        synchronized(renewalLock) {
                            if (cacheGeneration == generation && diskCache.dir?.uri == activeUri) {
                                rootDownloadsDir = diskCache
                                cacheValid = true
                                lastRenew = Clock.System.now()
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logcat(LogPriority.ERROR, e) { "Failed to initialize from disk cache" }
                    synchronized(renewalLock) {
                        if (cacheGeneration == generation) diskCacheFile.delete()
                    }
                }
            }
        }

        storageManager.changes
            .onEach { invalidateCache() }
            .launchIn(scope)
    }

    /**
     * Returns the ids of the downloaded chapters among the given chapters of one manga.
     *
     * @param chapters the chapters to query, all of the same manga.
     * @param mangaTitle the title of the manga to query.
     * @param sourceId the id of the source of the chapters.
     */
    fun getDownloadedChapterIds(chapters: List<Chapter>, mangaTitle: String, sourceId: Long): Set<Long> {
        renewCache()

        val mangaDir = rootDownloadsDir.sourceDirs[sourceId]?.mangaDirs?.get(provider.getMangaDirName(mangaTitle))
        if (mangaDir == null || mangaDir.chapterDirs.isEmpty()) return emptySet()

        return chapters
            .filter { chapter ->
                provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url)
                    .any { it in mangaDir.chapterDirs }
            }
            .mapTo(HashSet()) { it.id }
    }

    /**
     * Returns true if the chapter is downloaded.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
     * @param chapterUrl the url of the chapter to query
     * @param mangaTitle the title of the manga to query.
     * @param sourceId the id of the source of the chapter.
     */
    fun isChapterDownloaded(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        sourceId: Long,
    ): Boolean {
        renewCache()

        val sourceDir = rootDownloadsDir.sourceDirs[sourceId]
        if (sourceDir != null) {
            val mangaDir = sourceDir.mangaDirs[provider.getMangaDirName(mangaTitle)]
            if (mangaDir != null) {
                return provider.getValidChapterDirNames(
                    chapterName,
                    chapterScanlator,
                    chapterUrl,
                ).any { it in mangaDir.chapterDirs }
            }
        }
        return false
    }

    /**
     * Returns the amount of downloaded chapters.
     */
    fun getTotalDownloadCount(): Int {
        renewCache()

        // The disk index stores a folder shared by several ids once per id
        return rootDownloadsDir.sourceDirs.values.distinctBy { it.dir?.uri }.sumOf { sourceDir ->
            sourceDir.mangaDirs.values.sumOf { mangaDir ->
                mangaDir.chapterDirs.size
            }
        }
    }

    /**
     * Returns the amount of downloaded chapters for a manga.
     *
     * @param manga the manga to check.
     */
    fun getDownloadCount(manga: Manga): Int {
        renewCache()

        val sourceDir = rootDownloadsDir.sourceDirs[manga.source]
        if (sourceDir != null) {
            val mangaDir = sourceDir.mangaDirs[provider.getMangaDirName(manga.title)]
            if (mangaDir != null) {
                return mangaDir.chapterDirs.size
            }
        }
        return 0
    }

    /**
     * Returns the amount of downloaded chapters for each of the given manga, keyed by manga id.
     *
     * @param manga the manga to check.
     */
    fun getDownloadCounts(manga: List<Manga>): Map<Long, Int> {
        renewCache()

        val sourceDirs = rootDownloadsDir.sourceDirs
        return manga.associate {
            val mangaDirs = sourceDirs[it.source]?.mangaDirs
            // Building the directory name is the costly part, so it's skipped for sources without downloads
            val mangaDir = if (mangaDirs.isNullOrEmpty()) {
                null
            } else {
                mangaDirs[provider.getMangaDirName(it.title)]
            }
            it.id to (mangaDir?.chapterDirs?.size ?: 0)
        }
    }

    /**
     * Adds a chapter that has just been download to this cache.
     *
     * @param chapterDirName the downloaded chapter's directory name.
     * @param mangaUniFile the directory of the manga.
     * @param manga the manga of the chapter.
     */
    suspend fun addChapter(chapterDirName: String, mangaUniFile: UniFile, manga: Manga) {
        rootDownloadsDirMutex.withLock {
            // Retrieve the cached source directory or cache a new one
            var sourceDir = rootDownloadsDir.sourceDirs[manga.source]
            if (sourceDir == null) {
                val source = sourceManager.get(manga.source) ?: return
                val sourceUniFile = provider.findSourceDir(source) ?: return
                sourceDir = SourceDirectory(sourceUniFile)
                rootDownloadsDir.sourceDirs += manga.source to sourceDir
            }

            // Retrieve the cached manga directory or cache a new one
            val mangaDirName = provider.getMangaDirName(manga.title)
            var mangaDir = sourceDir.mangaDirs[mangaDirName]
            if (mangaDir == null) {
                mangaDir = MangaDirectory(mangaUniFile)
                sourceDir.mangaDirs += mangaDirName to mangaDir
            }

            // Save the chapter directory
            mangaDir.chapterDirs += chapterDirName
        }

        notifyChanges()
    }

    /**
     * Removes a chapter that has been deleted from this cache.
     *
     * @param chapter the chapter to remove.
     * @param manga the manga of the chapter.
     */
    suspend fun removeChapter(chapter: Chapter, manga: Manga) {
        rootDownloadsDirMutex.withLock {
            val sourceDir = rootDownloadsDir.sourceDirs[manga.source] ?: return
            val mangaDir = sourceDir.mangaDirs[provider.getMangaDirName(manga.title)] ?: return
            mangaDir.chapterDirs -=
                provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url).toSet()
        }

        notifyChanges()
    }

    /**
     * Removes a list of chapters that have been deleted from this cache.
     *
     * @param chapters the list of chapter to remove.
     * @param manga the manga of the chapter.
     */
    suspend fun removeChapters(chapters: List<Chapter>, manga: Manga) {
        rootDownloadsDirMutex.withLock {
            val sourceDir = rootDownloadsDir.sourceDirs[manga.source] ?: return
            val mangaDir = sourceDir.mangaDirs[provider.getMangaDirName(manga.title)] ?: return
            mangaDir.chapterDirs -= chapters
                .flatMap { provider.getValidChapterDirNames(it.name, it.scanlator, it.url) }
                .toSet()
        }

        notifyChanges()
    }

    /**
     * Removes a manga that has been deleted from this cache.
     *
     * @param manga the manga to remove.
     */
    suspend fun removeManga(manga: Manga) {
        rootDownloadsDirMutex.withLock {
            val sourceDir = rootDownloadsDir.sourceDirs[manga.source] ?: return
            val mangaDirName = provider.getMangaDirName(manga.title)
            if (sourceDir.mangaDirs.containsKey(mangaDirName)) {
                sourceDir.mangaDirs -= mangaDirName
            }
        }

        notifyChanges()
    }

    /**
     * Renames a manga in this cache.
     *
     * @param manga the manga being renamed.
     * @param mangaUniFile the manga's new directory.
     * @param newTitle the manga's new title.
     */
    suspend fun renameManga(manga: Manga, mangaUniFile: UniFile, newTitle: String) {
        rootDownloadsDirMutex.withLock {
            val sourceDir = rootDownloadsDir.sourceDirs[manga.source] ?: return
            val oldMangaDirName = provider.getMangaDirName(manga.title)
            var oldChapterDirs: Set<String>? = null
            // Save the old name's cached chapter dirs
            if (sourceDir.mangaDirs.containsKey(oldMangaDirName)) {
                oldChapterDirs = sourceDir.mangaDirs[oldMangaDirName]?.chapterDirs
                sourceDir.mangaDirs -= oldMangaDirName
            }

            // Retrieve/create the cached manga directory for new name
            val newMangaDirName = provider.getMangaDirName(newTitle)
            var mangaDir = sourceDir.mangaDirs[newMangaDirName]
            if (mangaDir == null) {
                mangaDir = MangaDirectory(mangaUniFile)
                sourceDir.mangaDirs += newMangaDirName to mangaDir
            }

            // Add the old chapters to new name's cache
            if (!oldChapterDirs.isNullOrEmpty()) {
                mangaDir.chapterDirs += oldChapterDirs
            }
        }

        notifyChanges()
    }

    suspend fun removeSource(source: Source) {
        rootDownloadsDirMutex.withLock {
            rootDownloadsDir.sourceDirs -= source.id
        }

        notifyChanges()
    }

    fun invalidateCache() = synchronized(renewalLock) {
        cacheGeneration++
        cacheValid = false
        lastRenew = null
        renewalJob?.cancel()
        updateDiskCacheJob?.cancel()
        diskCacheFile.delete()
        renewCache()
    }

    /**
     * Renews the downloads cache.
     */
    private fun renewCache(): Unit = synchronized(renewalLock) {
        // Avoid renewing cache if in the process nor too often
        if (lastRenew?.let { it + renewInterval >= Clock.System.now() } == true || renewalJob?.isActive == true) {
            return@synchronized
        }

        val previousJobs = renewalJobs.toList()
        val generation = cacheGeneration
        renewalJob = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                initJob.join()
                // Track all predecessors: an intermediate lazy job may be cancelled before its body runs.
                withContext(NonCancellable) { previousJobs.forEach { it.join() } }
                coroutineContext.ensureActive()
                rebuildCache(generation)
            } catch (exception: Exception) {
                if (exception is CancellationException) throw exception
                logcat(LogPriority.ERROR, exception) { "DownloadCache: failed to create cache" }
            } finally {
                synchronized(renewalLock) {
                    if (renewalJob == coroutineContext[Job]) {
                        _isInitializing.value = false
                        notifyChanges()
                    }
                }
            }
        }
        renewalJob?.let { job ->
            renewalJobs += job
            job.invokeOnCompletion { synchronized(renewalLock) { renewalJobs.remove(job) } }
        }
        renewalJob?.start()

        // Mainly to notify the indexing notifier UI
        notifyChanges(persist = false)
    }

    private suspend fun rebuildCache(generation: Long) = coroutineScope {
        if (lastRenew == null) {
            _isInitializing.emit(true)
        }

        // Try to wait until extensions and sources have loaded
        val sources = withTimeoutOrNull(30.seconds) { getSources() }
            ?: throw IOException("Could not load sources for the download index")

        val sourceIdsByDirName = sources.groupBy({ provider.getSourceDirName(it).lowercase() }, { it.id })

        rootDownloadsDirMutex.withLock {
            val updatedRootDir = RootDirectory(storageManager.getDownloadsDirectory())
            if (updatedRootDir.dir == null && rootDownloadsDir.dir != null) {
                throw IOException("Download directory is temporarily unavailable")
            }

            // Without a previous root, no configured storage starts empty. Provider failures abort the scan.
            updatedRootDir.sourceDirs = (updatedRootDir.dir?.listFilesOrThrow() ?: emptyArray())
                .filter { it.isDirectory && !it.name.isNullOrBlank() }
                .flatMap { dir ->
                    val sourceDir = SourceDirectory(dir)
                    sourceIdsByDirName[dir.name!!.lowercase()].orEmpty().map { it to sourceDir }
                }
                .toMap()

            updatedRootDir.sourceDirs.values.distinct().map { sourceDir ->
                async {
                    sourceDir.mangaDirs = sourceDir.dir.listFilesOrThrow()
                        .filter { it.isDirectory && !it.name.isNullOrBlank() }
                        .associate { it.name!! to MangaDirectory(it) }

                    sourceDir.mangaDirs.values.forEach { mangaDir ->
                        val chapterDirs = mangaDir.dir.listFilesOrThrow()
                            .mapNotNull {
                                when {
                                    // Ignore incomplete downloads
                                    it.name?.endsWith(Downloader.TMP_DIR_SUFFIX) == true -> null
                                    // Folder of images
                                    it.isDirectory -> it.name
                                    // CBZ files
                                    it.isFile && it.extension == "cbz" -> it.nameWithoutExtension
                                    // Anything else is irrelevant
                                    else -> null
                                }
                            }
                            .toMutableSet()

                        mangaDir.chapterDirs = chapterDirs
                    }
                }
            }
                .awaitAll()

            synchronized(renewalLock) {
                coroutineContext.ensureActive()
                if (cacheGeneration != generation) return@synchronized
                rootDownloadsDir = updatedRootDir
                cacheValid = true
                lastRenew = Clock.System.now()
            }
        }
    }

    private suspend fun getSources(): List<Source> {
        return sourceManager.getOnlineSources() + sourceManager.getStubSources()
    }

    private fun notifyChanges(persist: Boolean = true) {
        _changes.trySend(Unit)
        if (persist) updateDiskCache()
    }

    private var updateDiskCacheJob: Job? = null
    private fun updateDiskCache(): Unit = synchronized(renewalLock) {
        if (!cacheValid) return@synchronized
        val generation = cacheGeneration
        updateDiskCacheJob?.cancel()
        updateDiskCacheJob = scope.launch(Dispatchers.IO) {
            try {
                delay(1.seconds)
                val bytes = rootDownloadsDirMutex.withLock {
                    protoBuf.encodeToByteArray(rootDownloadsDir)
                }
                synchronized(renewalLock) {
                    ensureActive()
                    // Invalidation and disk commits share this lock; cancelled writers cannot restore stale data.
                    if (cacheValid && cacheGeneration == generation) {
                        val file = diskCacheFile
                        val pending = File(file.parentFile, "${file.name}.tmp")
                        try {
                            pending.writeBytes(bytes)
                            Files.move(
                                pending.toPath(),
                                file.toPath(),
                                StandardCopyOption.ATOMIC_MOVE,
                                StandardCopyOption.REPLACE_EXISTING,
                            )
                        } finally {
                            pending.delete()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(
                    priority = LogPriority.ERROR,
                    throwable = e,
                    message = { "Failed to write disk cache file" },
                )
            }
        }
    }
}

private fun UniFile?.listFilesOrThrow(): Array<UniFile> =
    this?.listFiles() ?: throw IOException("Could not list download directory: ${this?.uri}")

/**
 * Class to store the files under the root downloads directory.
 */
@Serializable
private class RootDirectory(
    @Contextual
    val dir: UniFile?,
    @Volatile
    var sourceDirs: Map<Long, SourceDirectory> = mapOf(),
)

/**
 * Class to store the files under a source directory.
 */
@Serializable
private class SourceDirectory(
    @Contextual
    val dir: UniFile?,
    @Volatile
    var mangaDirs: Map<String, MangaDirectory> = mapOf(),
)

/**
 * Class to store the files under a manga directory.
 */
@Serializable
private class MangaDirectory(
    @Contextual
    val dir: UniFile?,
    // Replaced rather than changed in place, so the lock-free lookups always read a consistent set
    @Volatile
    var chapterDirs: Set<String> = emptySet(),
)

private class UniFileAsStringSerializer(private val context: Context) : KSerializer<UniFile?> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("UniFile", PrimitiveKind.STRING)

    // Null fields are skipped by ProtoBuf before reaching this serializer
    override fun serialize(encoder: Encoder, value: UniFile?) {
        encoder.encodeString(value!!.uri.toString())
    }

    override fun deserialize(decoder: Decoder): UniFile? {
        return UniFile.fromUri(context, decoder.decodeString().toUri())
    }
}
