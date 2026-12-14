package org.simpmusic.lastfmradio.session

import com.maxrave.logger.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.simpmusic.lastfmradio.WallClock
import org.simpmusic.lastfmradio.api.LastfmPeriod
import org.simpmusic.lastfmradio.engine.ArtistKey
import org.simpmusic.lastfmradio.engine.ArtistPlays
import org.simpmusic.lastfmradio.engine.ArtistStats
import org.simpmusic.lastfmradio.engine.Candidate
import org.simpmusic.lastfmradio.engine.CatalogTrack
import org.simpmusic.lastfmradio.engine.RadioDataSource
import org.simpmusic.lastfmradio.engine.RadioPick
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.SimilarArtist
import org.simpmusic.lastfmradio.engine.SlotRule
import org.simpmusic.lastfmradio.engine.StationConfig
import org.simpmusic.lastfmradio.engine.StationKind
import org.simpmusic.lastfmradio.engine.TasteProfile
import org.simpmusic.lastfmradio.engine.TrackKey
import org.simpmusic.lastfmradio.engine.TrackRef
import org.simpmusic.lastfmradio.engine.buildPool
import org.simpmusic.lastfmradio.engine.buildProfile
import org.simpmusic.lastfmradio.engine.byScoreDescending
import org.simpmusic.lastfmradio.engine.candidateScores
import org.simpmusic.lastfmradio.engine.isSpaced
import org.simpmusic.lastfmradio.engine.mixSeedWeights
import org.simpmusic.lastfmradio.engine.neighbourIndex
import org.simpmusic.lastfmradio.engine.pickSeeds
import org.simpmusic.lastfmradio.engine.pickTrack
import org.simpmusic.lastfmradio.engine.precut
import org.simpmusic.lastfmradio.engine.referenceListeners
import org.simpmusic.lastfmradio.engine.sampleCandidate
import org.simpmusic.lastfmradio.engine.samplingWeight
import org.simpmusic.lastfmradio.engine.secondHopSources
import org.simpmusic.lastfmradio.engine.slotRules
import org.simpmusic.lastfmradio.engine.tagSeedWeights
import org.simpmusic.lastfmradio.engine.trackWeight
import kotlin.random.Random

private const val TAG = "LfmRadio"
private const val SECONDS_PER_DAY = 86_400L

/** The chart behind the first track (SPEC §4.8). All-time, so a user who was quiet lately still gets one. */
private val COLD_START_PERIOD = LastfmPeriod.OVERALL

/** A pick the caller accepted, with whatever its resolver returned (a YouTube Music match in the app). */
data class ResolvedPick<out M>(
    val pick: RadioPick,
    val match: M,
)

/**
 * One running station (SPEC §3.5): builds the candidate pool from Last.fm and hands out batches.
 *
 * Two sides share the object:
 * - **Expansion** fetches the profile and the similarity graph and publishes immutable snapshots of
 *   the pool as data arrives. It runs in [scope] in the background, so the first track doesn't wait
 *   for the 60–300 calls a cold expansion costs (§4.8).
 * - **Drawing** ([nextBatch]) reads the latest snapshot and owns the play history.
 *
 * Each side has its own [Mutex] (a coroutine lock: waiting for it suspends instead of blocking a
 * thread), and they meet only through [snapshot], a [MutableStateFlow] used as an atomic reference.
 * That keeps a long expansion from ever holding up a batch. Feedback can arrive from any thread and
 * goes through another atomic reference ([feedback]).
 *
 * [random] drives the draws; expansion gets its own generator seeded from it, so a seeded session is
 * reproducible however the two sides interleave.
 */
class RadioSession(
    val station: StationConfig,
    private val source: RadioDataSource,
    private val scope: CoroutineScope,
    private val tuning: RadioTuning = RadioTuning(),
    random: Random = Random.Default,
    private val clock: WallClock = WallClock.System,
    /** Picks from before an app restart (§3.4), oldest first; they count as played. */
    restoredHistory: List<RadioPick> = emptyList(),
) {
    private val drawRandom = random
    private val expandRandom = Random(random.nextLong())

    // ---- Expansion side: touched only while holding expandMutex. ----
    private val expandMutex = Mutex()
    private var expansionJob: Job? = null
    private var rounds = 0

    /**
     * The one-time cold start, guarded by its own lock rather than [expandMutex]. The background
     * expansion holds [expandMutex] for its whole run (minutes on a cold cache), and a draw must wait
     * for the cold start only, never for that.
     */
    private val startMutex = Mutex()
    private val coldStarted = CompletableDeferred<Unit>()
    private val charts = mutableMapOf<LastfmPeriod, List<ArtistPlays>>()
    private var loved: List<TrackRef> = emptyList()
    private var profile = TasteProfile.EMPTY
    private var seedWeights: Map<ArtistKey, Double> = emptyMap()
    private val names = mutableMapOf<ArtistKey, String>()
    private val firstHop = linkedMapOf<ArtistKey, List<SimilarArtist>>()
    private val secondHop = linkedMapOf<ArtistKey, List<SimilarArtist>>()
    private val stats = mutableMapOf<ArtistKey, ArtistStats>()
    private val statsRequested = mutableSetOf<ArtistKey>()
    private val recentScrobbles = mutableSetOf<TrackKey>()
    private val myTrackPlays = mutableMapOf<TrackKey, Long>()
    private val lovedTracks = mutableSetOf<TrackKey>()

    private val snapshot = MutableStateFlow(Snapshot.EMPTY)

    // ---- Drawing side: touched only while holding batchMutex. ----
    private val batchMutex = Mutex()
    private val history = mutableListOf<RadioPick>()
    private val playedTracks = mutableSetOf<TrackKey>()
    private val failedMatches = mutableSetOf<TrackKey>()
    private val exhausted = mutableSetOf<ArtistKey>()
    private val trackLists = mutableMapOf<ArtistKey, List<CatalogTrack>>()

    // Runs after the fields above (Kotlin runs initialisers and init blocks in source order). A
    // rebuilt station keeps its spacing and never replays a track it already handed out.
    init {
        history += restoredHistory
        restoredHistory.mapTo(playedTracks) { it.trackKey }
    }

    /** Session-only artist multipliers from skips and loves (§4.7). */
    private val feedback = MutableStateFlow<Map<ArtistKey, Double>>(emptyMap())

    /** The current drawable pool, best s(c) first. */
    val pool: List<Candidate> get() = snapshot.value.pool

    /** L_ref (§4.3), once enough of the user's top artists have listener counts. */
    val referenceListeners: Double? get() = snapshot.value.referenceListeners

    /** True once the background expansion has finished. */
    val isExpanded: Boolean get() = snapshot.value.complete

    /**
     * Up to [size] picks that [resolve] accepted (returned non-null), in play order.
     *
     * [resolve] is where the app matches a pick to YouTube Music; returning null rejects the pick
     * and the slot is drawn again (SPEC §3.3: never guess). A short or empty batch means the station
     * can't produce more right now; the caller decides on a fallback (§3.4).
     */
    suspend fun <M : Any> nextBatch(
        size: Int = tuning.batchSize,
        resolve: suspend (RadioPick) -> M?,
    ): List<ResolvedPick<M>> {
        ensureStarted()
        return batchMutex.withLock {
            val batch = mutableListOf<ResolvedPick<M>>()
            var lastResort = false
            while (batch.size < size) {
                val current = snapshot.value
                val batchArtists = batch.mapTo(HashSet()) { it.pick.artistKey }
                when (val slot = fillSlot(current, batchArtists, lastResort, resolve)) {
                    is SlotResult.Picked -> {
                        batch += ResolvedPick(slot.pick, slot.match)
                        history += slot.pick
                        playedTracks += slot.pick.trackKey
                        lastResort = false
                    }
                    SlotResult.OutOfDraws -> break
                    SlotResult.NoCandidates ->
                        when {
                            // Expansion still running: hand over what we have, or wait for the next snapshot.
                            !current.complete -> if (batch.isEmpty()) awaitNewerThan(current.version) else break
                            refill() -> Unit
                            // Never stall (§4.6): with nothing else left, one track with spacing dropped.
                            batch.isEmpty() && !lastResort -> lastResort = true
                            else -> break
                        }
                }
            }
            batch
        }
    }

    /** [nextBatch] without matching, for the preview tool and tests. */
    suspend fun nextPicks(size: Int = tuning.batchSize): List<RadioPick> = nextBatch(size) { Unit }.map { it.pick }

    /** Starts the station and waits for the full expansion; the preview tool and tests call this. */
    suspend fun prepare() {
        ensureStarted()
        expansionJob?.join()
    }

    /** Everything handed out so far, oldest first. */
    suspend fun history(): List<RadioPick> = batchMutex.withLock { history.toList() }

    /** A pick skipped after [listenedSeconds]; quick skips dampen the artist and its neighbours. */
    fun onSkipped(
        pick: RadioPick,
        listenedSeconds: Int,
    ) {
        if (listenedSeconds >= tuning.quickSkipSeconds) return
        val neighbours = snapshot.value.neighbours[pick.artistKey].orEmpty()
        // update { } is an atomic read-modify-write: it retries if another thread changed the map meanwhile.
        feedback.update { current ->
            current.toMutableMap().apply {
                this[pick.artistKey] = (this[pick.artistKey] ?: 1.0) * tuning.skipArtistFactor
                for (n in neighbours) this[n] = (this[n] ?: 1.0) * tuning.skipNeighbourFactor
            }
        }
    }

    /** A pick the user loved in the app (already sent to Last.fm by upstream's `setLoved`). */
    fun onLoved(pick: RadioPick) {
        feedback.update { current ->
            current + (pick.artistKey to (current[pick.artistKey] ?: 1.0) * tuning.loveArtistFactor)
        }
    }

    // ---- Drawing ----

    private sealed interface SlotResult<out M> {
        data class Picked<M>(
            val pick: RadioPick,
            val match: M,
        ) : SlotResult<M>

        data object NoCandidates : SlotResult<Nothing>

        data object OutOfDraws : SlotResult<Nothing>
    }

    private suspend fun <M : Any> fillSlot(
        current: Snapshot,
        batchArtists: Set<ArtistKey>,
        lastResort: Boolean,
        resolve: suspend (RadioPick) -> M?,
    ): SlotResult<M> {
        val allRules = drawRandom.slotRules(station, history.map { it.familiarity }, tuning)
        val rules =
            when {
                lastResort -> allRules.map { it.pool }.distinct().map { SlotRule(it, spacing = 0) }
                current.complete || history.isEmpty() -> allRules
                // While expansion runs, the other pool may just not be ready yet: falling back to it would
                // skew the known/new balance, so only the very first track (play immediately, §4.8) may.
                else -> allRules.filter { it.pool == allRules.first().pool }
            }
        val recentArtists = history.takeLast(tuning.artistSpacing).map { it.artistKey }
        val multipliers = feedback.value
        var draws = 0
        for (rule in rules) {
            val eligible =
                current.pool.filterTo(mutableListOf()) {
                    it.familiarity == rule.pool &&
                        it.artist !in exhausted &&
                        it.artist !in batchArtists &&
                        isSpaced(it.artist, recentArtists, rule.spacing)
                }
            while (eligible.isNotEmpty()) {
                if (draws == tuning.drawsPerSlot) return SlotResult.OutOfDraws
                draws++
                val candidate =
                    drawRandom.sampleCandidate(eligible) {
                        samplingWeight(it, station.temperature, multipliers[it.artist] ?: 1.0)
                    } ?: break
                val choice =
                    tracksFor(candidate)?.let { tracks ->
                        drawRandom.pickTrack(tracks, { isExcluded(it, current) }) { rank, key ->
                            trackWeight(rank, current.myTrackPlays[key] ?: 0L, key in current.lovedTracks, station.kind, tuning)
                        }
                    }
                if (choice == null) {
                    exhausted += candidate.artist
                    eligible.remove(candidate)
                    continue
                }
                val (track, key) = choice
                val pick =
                    RadioPick(
                        artist = track.artist,
                        title = track.title,
                        durationSeconds = track.durationSeconds,
                        artistKey = candidate.artist,
                        trackKey = key,
                        familiarity = candidate.familiarity,
                        score = candidate.adjustedScore,
                        listeners = candidate.listeners,
                    )
                val match = resolve(pick)
                if (match == null) {
                    failedMatches += key
                    continue
                }
                return SlotResult.Picked(pick, match)
            }
        }
        return SlotResult.NoCandidates
    }

    private fun isExcluded(
        key: TrackKey,
        current: Snapshot,
    ) = key in playedTracks || key in failedMatches || key in current.recentScrobbles

    private suspend fun tracksFor(candidate: Candidate): List<CatalogTrack>? {
        trackLists[candidate.artist]?.let { return it }
        val tracks = source.artistTopTracks(candidate.name, tuning.tracksPerArtist) ?: return null
        trackLists[candidate.artist] = tracks
        return tracks
    }

    private suspend fun awaitNewerThan(version: Int) {
        snapshot.first { it.version > version }
    }

    // ---- Expansion ----

    /**
     * Cold start (§4.8): one chart and the latest scrobbles, enough to draw the first track, then the
     * full expansion continues in the background.
     */
    private suspend fun ensureStarted() {
        // Every draw after the first returns here. (They used to take expandMutex instead, which made
        // each batch after the first wait for the whole expansion.)
        if (coldStarted.isCompleted) return
        startMutex.withLock {
            if (coldStarted.isCompleted) return
            expandMutex.withLock { coldStart() }
            expansionJob =
                scope.launch {
                    expandMutex.withLock {
                        try {
                            expandFully()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Logger.e(TAG, "Station expansion failed: ${e.message}")
                        } finally {
                            publish(complete = true)
                        }
                    }
                }
            // Completed last, so whoever sees it completed also sees expansionJob (prepare() joins it).
            coldStarted.complete(Unit)
        }
    }

    private suspend fun coldStart() {
        source.recentTracks(recentSince(), maxPages = 1)?.let { addRecent(it) }
        when (station.kind) {
            StationKind.SIMILAR_ARTIST -> {
                val seed = requireNotNull(station.seedArtist)
                val key = ArtistKey.of(seed)
                names[key] = seed
                seedWeights = mapOf(key to 1.0)
                statsRequested += key
                source.artistStats(seed)?.let { stats[key] = it }
            }
            StationKind.TAG -> {
                loadTagArtists()
                // An artist is drawable once its familiarity is known: info for the strongest few first.
                fetchStats(budget = tuning.fetchChunk)
            }
            StationKind.LIBRARY, StationKind.MIX, StationKind.DISCOVERY -> {
                source.topArtists(COLD_START_PERIOD, tuning.topArtistsPerPeriod)?.let { charts[COLD_START_PERIOD] = it }
                rebuildProfile()
            }
        }
        publish()
    }

    private suspend fun expandFully() {
        val since = recentSince()
        coroutineScope {
            // Independent requests go out together; results are applied afterwards, one at a time,
            // so no two coroutines write the same map.
            val periods = tuning.periodWeights.keys.filter { it !in charts }
            val chartCalls = periods.map { period -> async { period to source.topArtists(period, tuning.topArtistsPerPeriod) } }
            val recentCall = async { source.recentTracks(since, tuning.recentTracksMaxPages) }
            val topTracksCall = async { if (station.kind == StationKind.LIBRARY) source.topTracks(tuning.userTopTracksLimit) else null }
            val lovedCall = async { if (station.kind == StationKind.MIX) source.lovedTracks(tuning.lovedTracksLimit) else null }

            for ((period, chart) in chartCalls.awaitAll()) if (chart != null) charts[period] = chart
            recentCall.await()?.let { addRecent(it) }
            topTracksCall.await()?.forEach { myTrackPlays[TrackKey.of(it.artist, it.title)] = it.plays }
            lovedCall.await()?.let { tracks ->
                loved = tracks
                for (track in tracks) {
                    lovedTracks += TrackKey.of(track.artist, track.title)
                    names.getOrPut(ArtistKey.of(track.artist)) { track.artist }
                }
            }
        }
        rebuildProfile()
        publish()
        expandGraph()
        fetchStats()
        Logger.d(TAG, "Station ${station.kind} expanded: ${snapshot.value.pool.size} candidates")
    }

    /** One more round when the pool runs dry (§4.6): new seeds, the next second hop, a bigger pre-cut. */
    private suspend fun refill(): Boolean =
        expandMutex.withLock {
            if (rounds >= tuning.maxRefillRounds) return@withLock false
            rounds++
            expandGraph()
            fetchStats()
            publish(complete = true)
            true
        }

    private suspend fun expandGraph() {
        if (station.kind == StationKind.TAG) return expandTag()
        val sources =
            when (station.kind) {
                // Library plays only the user's own artists, and Tag stays on its genre: the graph
                // would add nothing either may use.
                StationKind.LIBRARY, StationKind.TAG -> emptyList()
                StationKind.SIMILAR_ARTIST -> seedWeights.keys.filter { it !in firstHop }
                StationKind.MIX, StationKind.DISCOVERY -> expandRandom.pickSeeds(seedWeights, tuning.seedCount, firstHop.keys)
            }
        fetchSimilar(sources, firstHop)
        if (station.kind == StationKind.DISCOVERY || station.kind == StationKind.SIMILAR_ARTIST) {
            // The nearest neighbours become drawable before the slower second ring is fetched.
            fetchStats(budget = tuning.earlyStatsArtists)
            val expanded = firstHop.keys + secondHop.keys
            fetchSimilar(secondHopSources(currentScores(), firstHop, expanded, tuning.secondHopSeeds), secondHop)
        }
    }

    private suspend fun fetchSimilar(
        artists: List<ArtistKey>,
        into: MutableMap<ArtistKey, List<SimilarArtist>>,
    ) = fetchInChunks(artists, { source.similarArtists(nameOf(it), tuning.similarPerArtist) }) { key, similar ->
        // A failed call still counts as expanded, so a broken artist page isn't retried forever.
        into[key] = similar.orEmpty()
        similar?.forEach { names.getOrPut(ArtistKey.of(it.name)) { it.name } }
    }

    /** Listener counts and the user's plays: the pre-cut pool first, then the artists behind L_ref. */
    private suspend fun fetchStats(budget: Int = precutBudget()) {
        val wanted = (precutKeys(currentScores(), budget) + referenceKeys()).distinct().filter { it !in statsRequested }
        fetchInChunks(wanted, { source.artistStats(nameOf(it)) }) { key, info ->
            statsRequested += key
            if (info != null) stats[key] = info
        }
    }

    private suspend fun <V> fetchInChunks(
        keys: List<ArtistKey>,
        fetch: suspend (ArtistKey) -> V?,
        apply: (ArtistKey, V?) -> Unit,
    ) {
        for (chunk in keys.chunked(tuning.fetchChunk)) {
            val results = coroutineScope { chunk.map { key -> async { key to fetch(key) } }.awaitAll() }
            for ((key, value) in results) apply(key, value)
            publish()
        }
    }

    private fun rebuildProfile() {
        profile = buildProfile(charts, tuning.periodWeights)
        for ((key, name) in profile.names) names.getOrPut(key) { name }
        seedWeights =
            when (station.kind) {
                StationKind.LIBRARY, StationKind.DISCOVERY -> profile.weights
                StationKind.MIX -> mixSeedWeights(profile, loved, tuning.mixLovedShare)
                StationKind.SIMILAR_ARTIST, StationKind.TAG -> seedWeights
            }
    }

    /** Tag's stand-in for the graph: its artists come from the tag alone. */
    private suspend fun expandTag() {
        // A tag.getTopArtists call that failed at the cold start gets another go every round.
        if (seedWeights.isEmpty()) loadTagArtists()
        // As in Discovery: the strongest artists and L_ref (§4.3) before the rest of the pre-cut.
        fetchStats(budget = tuning.earlyStatsArtists)
    }

    /** The Tag station's artists, strongest first (§2 Tag). An unknown tag leaves the station empty. */
    private suspend fun loadTagArtists() {
        val artists = source.tagTopArtists(requireNotNull(station.seedTag), tuning.tagArtistLimit) ?: return
        for (name in artists) names.getOrPut(ArtistKey.of(name)) { name }
        seedWeights = tagSeedWeights(artists, tuning.tagRankExponent)
    }

    private fun addRecent(tracks: List<TrackRef>) {
        for (track in tracks) recentScrobbles += TrackKey.of(track.artist, track.title)
    }

    private fun recentSince(): Long = clock.nowMillis() / 1000 - tuning.recentExclusionDays * SECONDS_PER_DAY

    private fun nameOf(key: ArtistKey) = names[key] ?: key.value

    private fun currentScores() =
        candidateScores(seedWeights, firstHop, secondHop, tuning.similarityExponent, tuning.secondHopDamping)

    private fun precutKeys(
        scores: Map<ArtistKey, Double>,
        budget: Int = precutBudget(),
    ) = precut(scores, profile.plays, tuning.knownMinPlays, budget, station.newShare)

    /** The pre-cut grows with each refill round (§4.6). */
    private fun precutBudget() = tuning.popularityPrecut * (rounds + 1)

    private fun referenceKeys() =
        profile.weights.keys
            .sortedWith(byScoreDescending(profile.weights))
            .take(tuning.referenceArtistCount)

    private fun publish(complete: Boolean = false) {
        val scores = currentScores()
        val reference = referenceListeners(referenceKeys().mapNotNull { stats[it]?.listeners })
        val pool = buildPool(precutKeys(scores), scores, profile.plays, stats, names, reference, station.popularityAlpha, tuning)
        snapshot.value =
            Snapshot(
                version = snapshot.value.version + 1,
                pool = pool,
                neighbours = neighbourIndex(firstHop + secondHop),
                recentScrobbles = recentScrobbles.toSet(),
                myTrackPlays = myTrackPlays.toMap(),
                lovedTracks = lovedTracks.toSet(),
                referenceListeners = reference,
                complete = complete || snapshot.value.complete,
            )
    }

    /** What drawing needs from expansion, frozen at one moment. */
    private class Snapshot(
        val version: Int,
        val pool: List<Candidate>,
        val neighbours: Map<ArtistKey, Set<ArtistKey>>,
        val recentScrobbles: Set<TrackKey>,
        val myTrackPlays: Map<TrackKey, Long>,
        val lovedTracks: Set<TrackKey>,
        val referenceListeners: Double?,
        val complete: Boolean,
    ) {
        companion object {
            val EMPTY = Snapshot(0, emptyList(), emptyMap(), emptySet(), emptyMap(), emptySet(), null, false)
        }
    }
}
