package org.simpmusic.lastfmradio.api

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResponseCacheTest {
    private val fileSystem = FakeFileSystem()
    private val directory = "/cache/lastfm".toPath()
    private val clock = ManualClock()

    private fun TestScope.cache(
        directory: okio.Path? = this@ResponseCacheTest.directory,
        memoryCapacity: Int = ResponseCache.DEFAULT_MEMORY_CAPACITY,
    ) = ResponseCache(directory, fileSystem, clock, memoryCapacity, ioDispatcher = StandardTestDispatcher(testScheduler))

    @AfterTest
    fun noLeakedFileHandles() = fileSystem.checkNoOpenFiles()

    @Test
    fun `entries survive a restart`() =
        runTest {
            cache().put("k", "body")

            assertEquals(CachedResponse("k", clock.millis, "body"), cache().get("k"))
        }

    @Test
    fun `a later put replaces the entry and its timestamp`() =
        runTest {
            val cache = cache()
            cache.put("k", "old")
            clock.millis += 1_000
            cache.put("k", "new")

            assertEquals(CachedResponse("k", clock.millis, "new"), cache().get("k"))
            assertEquals(1, fileSystem.list(directory).size, "no temp files left behind")
        }

    @Test
    fun `memory is bounded, the disk keeps everything`() =
        runTest {
            val cache = cache(memoryCapacity = 2)
            cache.put("a", "1")
            cache.put("b", "2")
            cache.put("c", "3") // evicts "a" from memory

            assertEquals("1", cache.get("a")?.body)
            assertEquals(3, fileSystem.list(directory).size)
        }

    @Test
    fun `a corrupt file is a miss and is removed`() =
        runTest {
            val file = directory / ResponseCache.fileNameFor("k")
            fileSystem.createDirectories(directory)
            fileSystem.write(file) { writeUtf8("{ not json") }

            assertNull(cache().get("k"))
            assertFalse(fileSystem.exists(file))
        }

    @Test
    fun `without a directory nothing touches the disk`() =
        runTest {
            val cache = cache(directory = null)
            cache.put("k", "body")

            assertEquals("body", cache.get("k")?.body)
            assertTrue(fileSystem.allPaths.none { it.name.endsWith(".json") })
        }

    @Test
    fun `file names don't reveal the key`() {
        val name = ResponseCache.fileNameFor("user.gettopartists?user=someone")
        assertFalse("someone" in name)
        assertTrue(name.endsWith(".json"))
    }
}
