package eu.kanade.tachiyomi.source

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.builtin.cosplaytele.CosplayteleSource
import eu.kanade.tachiyomi.source.builtin.ehentai.EhentaiSource
import eu.kanade.tachiyomi.source.builtin.fourkhd.FourKhdSource
import eu.kanade.tachiyomi.source.builtin.jmcomic.JmcomicSource
import eu.kanade.tachiyomi.source.builtin.picacg.PicacgSource
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import mihon.core.metro.AppCoroutineScope
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import java.util.concurrent.ConcurrentHashMap

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class AndroidSourceManager(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val sourceRepository: StubSourceRepository,
    private val localSource: LocalSource,
    private val picacgSource: PicacgSource,
    private val jmcomicSource: JmcomicSource,
    private val cosplayteleSource: CosplayteleSource,
    private val ehentaiSource: EhentaiSource,
    private val fourKhdSource: FourKhdSource,
    private val downloadManager: Lazy<DownloadManager>,
) : SourceManager {

    /**
     * Null until the extensions have loaded, so that nothing observes the empty seed value.
     */
    private val sourcesMapFlow = MutableStateFlow<Map<Long, Source>?>(null)

    private val stubSourcesMap = ConcurrentHashMap<Long, StubSource>()

    override val sources: Flow<List<Source>> = sourcesMapFlow
        .filterNotNull()
        .map { it.values.toList() }

    init {
        sourcesMapFlow.value = ConcurrentHashMap<Long, Source>(
            mapOf(
                LocalSource.ID to localSource,
                picacgSource.id to picacgSource,
                jmcomicSource.id to jmcomicSource,
                cosplayteleSource.id to cosplayteleSource,
                ehentaiSource.id to ehentaiSource,
                fourKhdSource.id to fourKhdSource,
            ),
        )

        registerStubSource(StubSource.from(picacgSource))
        registerStubSource(StubSource.from(jmcomicSource))
        registerStubSource(StubSource.from(cosplayteleSource))
        registerStubSource(StubSource.from(ehentaiSource))
        registerStubSource(StubSource.from(fourKhdSource))

        scope.launch {
            sourceRepository.subscribeAll()
                .collectLatest { sources ->
                    val stubs = sources.associateBy { it.id }
                    stubSourcesMap.putAll(stubs)
                    stubSourcesMap.keys.retainAll(stubs.keys)
                }
        }
    }

    /**
     * Waits for built-in sources to be initialized.
     */
    private suspend fun sourcesMap(): Map<Long, Source> = sourcesMapFlow.filterNotNull().first()

    override suspend fun get(sourceKey: Long): Source? {
        return sourcesMap()[sourceKey]
    }

    override suspend fun getOrStub(sourceKey: Long): Source {
        return sourcesMap()[sourceKey] ?: stubSourcesMap.getOrPut(sourceKey) {
            createStubSource(sourceKey)
        }
    }

    override suspend fun getAll(): List<Source> {
        return sourcesMap().values.toList()
    }

    override suspend fun getOnlineSources(): List<HttpSource> {
        return sourcesMap().values.filterIsInstance<HttpSource>()
    }

    override suspend fun getStubSources(): List<StubSource> {
        val onlineSourceIds = getOnlineSources().map { it.id }
        return stubSourcesMap.values.filterNot { it.id in onlineSourceIds }
    }

    private fun registerStubSource(source: StubSource) {
        scope.launch {
            val dbSource = sourceRepository.getStubSource(source.id)
            if (dbSource == source) return@launch
            sourceRepository.upsertStubSource(source.id, source.language, source.name)
            if (dbSource != null) {
                downloadManager.value.renameSource(dbSource, source)
            }
        }
    }

    private suspend fun createStubSource(id: Long): StubSource {
        sourceRepository.getStubSource(id)?.let {
            return it
        }
        return StubSource(id = id, language = "", name = "")
    }
}
