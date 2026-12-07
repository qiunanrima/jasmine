package eu.kanade.tachiyomi.util.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DiskUtilTest {

    @Test
    fun `SAF primary folders resolve to the volume rather than URI paths`() {
        assertEquals(
            "/storage/emulated/0",
            DiskUtil.externalStorageVolumePath("primary:Books/Downloads", "/storage/emulated/0"),
        )
        assertEquals(
            "/storage/emulated/10",
            DiskUtil.externalStorageVolumePath("primary:", "/storage/emulated/10"),
        )
    }

    @Test
    fun `SAF removable and adopted volumes resolve independently of primary storage`() {
        assertEquals(
            "/storage/1234-ABCD",
            DiskUtil.externalStorageVolumePath("1234-ABCD:Books", "/storage/emulated/0"),
        )
        assertEquals(
            "/storage/12345678-abcd-1234-abcd-123456789abc",
            DiskUtil.externalStorageVolumePath("12345678-abcd-1234-abcd-123456789abc:Books", "/storage/emulated/0"),
        )
    }

    @Test
    fun `unknown provider identifiers are never treated as filesystem paths`() {
        listOf("primary", "raw:/storage/emulated/0", "../data:Books", "/storage:Books", "unknown:Books").forEach {
            assertNull(DiskUtil.externalStorageVolumePath(it, "/storage/emulated/0"))
        }
    }
}
