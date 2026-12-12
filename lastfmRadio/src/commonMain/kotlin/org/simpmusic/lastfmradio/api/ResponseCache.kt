package org.simpmusic.lastfmradio.api

import com.maxrave.logger.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.IOException
import okio.Path
import org.simpmusic.lastfmradio.WallClock

private const val TAG = "LfmRadio"

/** One cached response: the raw body as Last.fm sent it, and when it was stored. */
@Serializable
data class CachedResponse(
    val key: String,
    val storedAtMillis: Long,
    val body: String,
)

/**
 * Raw Last.fm response bodies, keyed by method and sorted parameters (SPEC §3.2).
 *
 * Two layers: a small in-memory LRU for the hot set, and one JSON file per entry under [directory] so
 * graph data with a TTL of weeks survives app restarts. A null [directory] keeps memory only.
 *
 * Bodies are stored raw, not as decoded models, so a model change never invalidates the cache. The
 * cache doesn't judge freshness: it returns the entry with its timestamp and the client compares
 * that with the method's TTL, so an expired entry is still here to serve when the network fails.
 *
 * Use one instance per directory; entries are guarded by this instance's lock only.
 */
class ResponseCache(
    private val directory: Path?,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
    private val clock: WallClock = WallClock.System,
    private val memoryCapacity: Int = DEFAULT_MEMORY_CAPACITY,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()

    // Insertion-ordered; a hit is moved to the end, so the first key is the least recently used.
    // (LinkedHashMap's access-order mode is JVM-only.)
    private val memory = LinkedHashMap<String, CachedResponse>()

    suspend fun get(key: String): CachedResponse? =
        mutex.withLock {
            memory.remove(key)?.let { hit ->
                memory[key] = hit
                return@withLock hit
            }
            readFile(key)?.also(::remember)
        }

    suspend fun put(
        key: String,
        body: String,
    ) {
        val entry = CachedResponse(key = key, storedAtMillis = clock.nowMillis(), body = body)
        mutex.withLock {
            remember(entry)
            writeFile(entry)
        }
    }

    private fun remember(entry: CachedResponse) {
        memory.remove(entry.key)
        memory[entry.key] = entry
        while (memory.size > memoryCapacity) memory.remove(memory.keys.first())
    }

    private suspend fun readFile(key: String): CachedResponse? {
        val path = pathFor(key) ?: return null
        return withContext(ioDispatcher) {
            if (!fileSystem.exists(path)) return@withContext null
            try {
                val entry = fileJson.decodeFromString(CachedResponse.serializer(), fileSystem.read(path) { readUtf8() })
                // A different key under the same name would mean a SHA-256 collision; treat it as a miss.
                entry.takeIf { it.key == key }
            } catch (e: IOException) {
                dropUnreadable(path, e)
            } catch (e: IllegalArgumentException) { // SerializationException is one
                dropUnreadable(path, e)
            }
        }
    }

    private fun dropUnreadable(
        path: Path,
        cause: Exception,
    ): CachedResponse? {
        Logger.w(TAG, "Dropping unreadable cache file ${path.name}: ${cause.message}")
        try {
            fileSystem.delete(path)
        } catch (_: IOException) {
            // Best effort; the next write replaces it anyway.
        }
        return null
    }

    private suspend fun writeFile(entry: CachedResponse) {
        val path = pathFor(entry.key) ?: return
        withContext(ioDispatcher) {
            try {
                fileSystem.createDirectories(path.parent!!)
                // Write beside the target, then move it over: a crash mid-write leaves the old entry intact.
                val temp = path.parent!! / "${path.name}.tmp"
                fileSystem.write(temp) { writeUtf8(fileJson.encodeToString(CachedResponse.serializer(), entry)) }
                fileSystem.atomicMove(temp, path)
            } catch (e: IOException) {
                // The memory layer still has it; a lost disk entry only costs a refetch after restart.
                Logger.w(TAG, "Could not write cache file ${path.name}: ${e.message}")
            }
        }
    }

    private fun pathFor(key: String): Path? = directory?.let { it / fileNameFor(key) }

    companion object {
        const val DEFAULT_MEMORY_CAPACITY = 256

        private val fileJson = Json { ignoreUnknownKeys = true }

        /** Keys hold artist names and usernames, so files are named by hash, not by key. */
        internal fun fileNameFor(key: String): String = key.encodeUtf8().sha256().hex() + ".json"
    }
}
