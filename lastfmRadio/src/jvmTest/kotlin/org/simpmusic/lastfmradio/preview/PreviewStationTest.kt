package org.simpmusic.lastfmradio.preview

import kotlinx.coroutines.test.runTest
import org.simpmusic.lastfmradio.engine.StationConfig
import org.simpmusic.lastfmradio.engine.StationKind
import org.simpmusic.lastfmradio.engine.SyntheticLibrary
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The preview tool end to end on the synthetic graph (jvmTest sees commonTest's helpers). */
class PreviewStationTest {
    @Test
    fun rendersPicksAndTheBalanceReport() =
        runTest {
            val output = previewStation(SyntheticLibrary(), StationConfig(StationKind.DISCOVERY), 30, Random(1))
            println(output)
            assertEquals(30, Regex("""^\s+\d+ {2}Artist """, RegexOption.MULTILINE).findAll(output).count())
            assertTrue("share new" in output && "spacing violations    0" in output)
        }

    @Test
    fun parsesArguments() {
        val options = parseArgs(arrayOf("--user", "someone", "--station", "similar", "--artist", "Burial", "--alpha", "0.5", "--seed", "3"))!!
        assertEquals(StationKind.SIMILAR_ARTIST, options.station.kind)
        assertEquals("Burial", options.station.seedArtist)
        assertEquals(0.5, options.station.popularityAlpha)
        assertEquals(50, options.count)
        assertNull(parseArgs(arrayOf("--user", "someone", "--station", "similar")), "similar needs --artist")
        assertNull(parseArgs(arrayOf("--station", "mix")), "--user is required")
        assertNull(parseArgs(arrayOf("--user", "x", "--station", "library", "--new", "0.5")), "Library can't take new artists")
    }
}
