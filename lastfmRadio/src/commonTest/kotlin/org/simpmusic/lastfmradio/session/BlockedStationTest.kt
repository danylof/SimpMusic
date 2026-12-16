package org.simpmusic.lastfmradio.session

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.simpmusic.lastfmradio.WallClock
import org.simpmusic.lastfmradio.engine.BlockedArtist
import org.simpmusic.lastfmradio.engine.BlockedSong
import org.simpmusic.lastfmradio.engine.Blocklist
import org.simpmusic.lastfmradio.engine.RadioPick
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.Released
import org.simpmusic.lastfmradio.engine.StationConfig
import org.simpmusic.lastfmradio.engine.StationKind
import org.simpmusic.lastfmradio.engine.SyntheticCatalog
import org.simpmusic.lastfmradio.engine.SyntheticLibrary
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/** Blocked artists and songs (SPEC §2 "Blocked") never come out of a station. */
class BlockedStationTest {
    private val clock = WallClock { 1_765_000_000_000L }

    private fun TestScope.session(
        station: StationConfig,
        lib: SyntheticLibrary,
        blocked: () -> Blocklist,
    ) = RadioSession(station, lib, backgroundScope, RadioTuning(), Random(42), clock, catalog = SyntheticCatalog(lib), blocked = blocked)

    private suspend fun RadioSession.draw(n: Int): List<RadioPick> {
        prepare()
        val picks = mutableListOf<RadioPick>()
        while (picks.size < n) {
            val batch = nextPicks()
            assertTrue(batch.isNotEmpty(), "${station.kind} stalled after ${picks.size} picks")
            picks += batch
        }
        return picks.take(n)
    }

    private fun stations(lib: SyntheticLibrary) =
        listOf(
            StationConfig(StationKind.LIBRARY),
            StationConfig(StationKind.MIX),
            StationConfig(StationKind.DISCOVERY),
            StationConfig(StationKind.SIMILAR_ARTIST, seedArtist = lib.name(lib.profile.first())),
            StationConfig(StationKind.TAG, seedTag = lib.tagName(1)),
            StationConfig(StationKind.TAG, seedTag = lib.tagName(1), released = Released.RECENT),
        )

    /** The user's ten heaviest artists, and ten in tag 1 they never played. */
    private fun blockedArtists(lib: SyntheticLibrary): List<String> =
        (lib.profile.take(10) + (100 until 200).filter { it !in lib.profile }.take(10)).map(lib::name)

    @Test
    fun blockedArtistsAreNeverDrawn() =
        runTest {
            val lib = SyntheticLibrary()
            val names = blockedArtists(lib)
            val list = names.fold(Blocklist()) { acc, name -> acc.with(BlockedArtist(name)) }
            for (station in stations(lib)) {
                val played = session(station, lib) { list }.draw(150).map { it.artist }.toSet()
                assertTrue(played.none { it in names }, "${station.kind} ${station.released} played ${played.filter { it in names }}")
            }
        }

    @Test
    fun blockedSongsAreNeverDrawnButTheirArtistsStillPlay() =
        runTest {
            val lib = SyntheticLibrary()
            // Every top artist's five best songs: the ones a Library station leans on most.
            val songs = lib.profile.take(20).flatMap { a -> (0 until 5).map { r -> BlockedSong("v$a-$r", lib.title(a, r), listOf(lib.name(a))) } }
            val list = songs.fold(Blocklist()) { acc, song -> acc.with(song) }
            val blockedTitles = songs.mapTo(HashSet()) { it.title }
            val picks = session(StationConfig(StationKind.LIBRARY), lib) { list }.draw(300)
            assertTrue(picks.none { it.title in blockedTitles }, "played ${picks.filter { it.title in blockedTitles }.map { it.title }}")
            assertTrue(picks.any { it.artist == lib.name(lib.profile.first()) }, "the top artist's other songs should still play")
        }

    @Test
    fun aBlockMidStationAppliesFromTheNextDraw() =
        runTest {
            val lib = SyntheticLibrary()
            var list = Blocklist()
            val session = session(StationConfig(StationKind.MIX), lib) { list }
            val before = session.draw(30).map { it.artist }.toSet()
            list = before.fold(list) { acc, name -> acc.with(BlockedArtist(name)) }
            val after = session.draw(150).map { it.artist }
            assertTrue(after.none { it in before }, "still played ${after.filter { it in before }.toSet()}")
        }

    @Test
    fun aSimilarToStationAroundABlockedArtistPlaysItsNeighbours() =
        runTest {
            val lib = SyntheticLibrary()
            val seed = lib.name(lib.profile.first())
            val list = Blocklist().with(BlockedArtist(seed))
            val picks = session(StationConfig(StationKind.SIMILAR_ARTIST, seedArtist = seed), lib) { list }.draw(60)
            assertTrue(picks.none { it.artist == seed })
        }
}
