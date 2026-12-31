package eu.kanade.tachiyomi.ui.more

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import eu.kanade.tachiyomi.network.NetworkHelper
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class NewUpdateDownloadIsolationTest {
    @TempDir
    lateinit var cacheDir: File

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `cancelled screen cannot overwrite or delete a newer download`(failOldCopy: Boolean) = runBlocking {
        val oldReadStarted = CountDownLatch(1)
        val releaseOldRead = CountDownLatch(1)
        val oldData = Buffer().writeUtf8("OLD")
        val oldBody = object : ResponseBody() {
            private val bufferedSource = object : Source {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    oldReadStarted.countDown()
                    check(releaseOldRead.await(10, TimeUnit.SECONDS)) { "Old copy was not released" }
                    if (failOldCopy) throw IOException("Late copy failure")
                    return oldData.read(sink, byteCount)
                }

                override fun timeout(): Timeout = Timeout.NONE
                override fun close() = Unit
            }.buffer()

            override fun contentType() = "application/vnd.android.package-archive".toMediaType()
            override fun contentLength(): Long = 3
            override fun source(): BufferedSource = bufferedSource
        }
        val oldModel = model(oldBody)
        val oldStore = ViewModelStore().apply { put("update", oldModel) }
        val newModel = model("NEW".toResponseBody())
        val newStore = ViewModelStore().apply { put("update", newModel) }
        val oldJob = oldModel.viewModelScope.coroutineContext[Job]!!

        try {
            oldModel.startDownload()
            assertTrue(oldReadStarted.await(10, TimeUnit.SECONDS))
            oldStore.clear()

            newModel.startDownload()
            withTimeout(10_000) { newModel.state.first { it.stage == NewUpdateScreenModel.Stage.Downloaded } }
            val newApk = cacheDir.listFiles().orEmpty().single { it.readText() == "NEW" }

            releaseOldRead.countDown()
            withTimeout(10_000) { oldJob.join() }

            assertTrue(newApk.isFile)
            assertEquals("NEW", newApk.readText())
        } finally {
            releaseOldRead.countDown()
            oldStore.clear()
            newStore.clear()
            withTimeout(10_000) { oldJob.join() }
        }
    }

    private fun model(body: ResponseBody): NewUpdateScreenModel {
        val context = mockk<Context>()
        every { context.externalCacheDir } returns cacheDir
        every { context.cacheDir } returns cacheDir
        val network = mockk<NetworkHelper>()
        every { network.client } returns OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body)
                    .build()
            }
            .build()
        return NewUpdateScreenModel("", "https://example.test/update.apk", context, network, mockk(relaxed = true))
    }
}
