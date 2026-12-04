package eu.kanade.tachiyomi.data.download

import com.hippo.unifile.UniFile
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.IOException

class DownloaderCommitTest {
    @Test
    fun `failed final rename raises an error without deleting temporary download`() {
        val file = mockk<UniFile> { every { renameTo("chapter.cbz") } returns false }
        val images = mockk<UniFile>()

        assertThrows(IOException::class.java) { commitChapterArchive(file, "chapter.cbz", images) }

        verify(exactly = 0) { file.delete() }
        verify(exactly = 0) { images.delete() }
    }

    @Test
    fun `archive image cleanup only happens after successful commit`() {
        val file = mockk<UniFile> { every { renameTo("chapter.cbz") } returns true }
        val images = mockk<UniFile> { every { delete() } returns true }

        commitChapterArchive(file, "chapter.cbz", images)

        verifyOrder {
            file.renameTo("chapter.cbz")
            images.delete()
        }
    }

    @Test
    fun `successful final rename commits the requested name`() {
        val file = mockk<UniFile> { every { renameTo("chapter") } returns true }

        file.renameOrThrow("chapter")

        verify(exactly = 1) { file.renameTo("chapter") }
    }
}
