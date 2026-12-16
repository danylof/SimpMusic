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
import org.simpmusic.lastfmradio.engine.ArtistReleases
import org.simpmusic.lastfmradio.engine.ArtistStats
import org.simpmusic.lastfmradio.engine.Blocklist
import org.simpmusic.lastfmradio.engine.Candidate
import org.simpmusic.lastfmradio.engine.CatalogTrack
import org.simpmusic.lastfmradio.engine.RadioDataSource
import org.simpmusic.lastfmradio.engine.RadioPick
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.ReleaseCatalog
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
import org.simpmusic.lastfmradio.engine.releasesIn
import org.simpmusic.lastfmradio.engine.sampleCandidate
import org.simpmusic.lastfmradio.engine.samplingWeight
import org.simpmusic.lastfmradio.engine.secondHopSources
import org.simpmusic.lastfmradio.engine.slotRules
import org.simpmusic.lastfmradio.engine.tagSeedWeights
import org.simpmusic.lastfmradio.engine.trackWeight
import org.simpmusic.lastfmradio.engine.verifiedArtist
import org.simpmusic.lastfmradio.engine.yearOf
import org.simpmusic.lastfmradio.match.isCredited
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
    /** Release years and tracks for [StationConfig.released]; without one, a filtered station finds nothing. */
    private val catalog: ReleaseCatalog? = null,
    /** What the user blocked (SPEC §2 "Blocked"), read at every draw so a change applies to the next track. */
    private val blocked: () -> Blocklist = { Blocklist.NONE },
) {
    private val drawRandom = random
    private val expandRandom = Random(random.nextLong())

    /** The Released filter's years, fixed when the station starts; null plays Last.fm's top tracks. */
    private val releaseYears: IntRange? = station.released.years(yearOf(clock.nowMillis()))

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

    /** The user's plays per artist from the deep all-time chart ([RadioTuning.libraryChartLimit]). */
    private val libraryPlays = mutableMapOf<ArtistKey, Long>()

    /** What known/new and the pre-cut go by: the profile's plays and [libraryPlays] together. */
    private var knownPlays: Map<ArtistKey, Long> = emptyMap()
    private var seedWeights: Map<ArtistKey, Double> = emptyMap()
    private val names = mutableMapOf<ArtistKey, String>()
    private val firstHop = linkedMapOf<ArtistKey, List<SimilarArtist>>()
    private val secondHop = linkedMapOf<ArtistKey, List<SimilarArtist>>()
    private val stats = mutableMapOf<ArtistKey, ArtistStats>()
    private val statsRequested = mutableSetOf<ArtistKey>()
    private val recentScrobbles = mutableSetOf<TrackKey>()
    private val myTrackPlays = mutableMapOf<TrackKey, Long>()
    private val lovedTracks = mutableSetOf<TrackKey>()

    /**
     * Released filter: every artist checked against the catalogue so far. Null means checked and
     * left out (not found, not verifiable, or nothing in range); only the others are drawable.
     */
    private val releaseChecks = mutableMapOf<ArtistKey, ArtistReleases?>()

    private val snapshot = MutableStateFlow(Snapshot.EMPTY)

    // ---- Drawing side: touched only while holding batchMutex. ----
    private val batchMutex = Mutex()
    private val history = mutableListOf<RadioPick>()
    private val playedTracks = mutableSetOf<TrackKey>()
    private val failedMatches = mutableSetOf<TrackKey>()
    private val exhausted = mutableSetOf<ArtistKey>()
    private val trackLists = mutableMapOf<ArtistKey, List<CatalogTrack>>()

    /**
     * The open slot's rules. A slot's pool is drawn once and kept until the slot is filled, across
     * waits and calls: drawing again whenever one pool isn't ready yet would favour the pool that is.
     */
    private var pendingRules: List<SlotRule>? = null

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
                val rules =
                    pendingRules ?: drawRandom.slotRules(station, history.map { it.familiarity }, tuning).also { pendingRules = it }
                when (val slot = fillSlot(current, rules, batchArtists, lastResort, resolve)) {
                    is SlotResult.Picked -> {
                        batch += ResolvedPick(slot.pick, slot.match)
                        history += slot.pick
                        playedTracks += slot.pick.trackKey
                        pendingRules = null
                        lastResort = false
                    }
                    // Every draw failed (no tracks or no match). With nothing to hand over yet and the
                    // pool still growing, wait for more artists rather than end the station.
                    SlotResult.OutOfDraws -> if (batch.isEmpty() && !current.complete) awaitNewerThan(current.version) else break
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
        allRules: List<SlotRule>,
        batchArtists: Set<ArtistKey>,
        lastResort: Boolean,
        resolve: suspend (RadioPick) -> M?,
    ): SlotResult<M> {
        val rules =
            when {
                lastResort -> allRules.map { it.pool }.distinct().map { SlotRule(it, spacing = 0) }
                current.complete || history.isEmpty() -> allRules
                // While expansion runs the pool is still growing, so a slot waits for its own pool at full
                // spacing rather than bending the rules: the other pool would skew the known/new balance and
                // a shorter spacing would repeat artists. Only the very first track may (play immediately, §4.8).
                else -> allRules.filter { it.pool == allRules.first().pool && it.spacing == tuning.artistSpacing }
            }
        val recentArtists = history.takeLast(tuning.artistSpacing).map { it.artistKey }
        val multipliers = feedback.value
        val blocklist = blocked()
        var draws = 0
        for (rule in rules) {
            val eligible =
                current.pool.filterTo(mutableListOf()) {
                    it.familiarity == rule.pool &&
                        it.artist !in exhausted &&
                        !blocklist.blocksArtist(it.name) &&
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
                // Release tracks are weighted by their Last.fm rank where Last.fm knows them, otherwise
                // like the last of an artist's top tracks: brand-new songs barely have plays yet.
                val ranks = current.releases[candidate.artist]?.lastfmRanks
                val choice =
                    tracksFor(candidate, current)?.let { tracks ->
                        val blockedKeys = tracks.filter { isBlocked(it, blocklist) }.mapTo(HashSet()) { TrackKey.of(it.artist, it.title) }
                        drawRandom.pickTrack(tracks, { isExcluded(it, current) || it in blockedKeys }) { rank, key ->
                            val r = if (ranks == null) rank else ranks[key] ?: tuning.tracksPerArtist
                            trackWeight(r, current.myTrackPlays[key] ?: 0L, key in current.lovedTracks, station.kind, tuning)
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
                        match = track.match,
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

    private fun isBlocked(
        track: CatalogTrack,
        blocklist: Blocklist,
    ) = blocklist.blocks(null, track.title, listOf(track.artist)) || track.match?.let { blocklist.blocks(it) } == true

    private suspend fun tracksFor(
        candidate: Candidate,
        current: Snapshot,
    ): List<CatalogTrack>? {
        trackLists[candidate.artist]?.let { return it }
        val tracks =
            if (releaseYears == null) {
                source.artistTopTracks(candidate.name, tuning.tracksPerArtist)
            } else {
                current.releases[candidate.artist]?.let { releaseTracks(candidate.name, it) }
            } ?: return null
        trackLists[candidate.artist] = tracks
        return tracks
    }

    /** The tracks of a few of the artist's releases in range, as the catalogue lists them. */
    private suspend fun releaseTracks(
        name: String,
        found: ArtistReleases,
    ): List<CatalogTrack>? {
        val catalog = catalog ?: return null
        val chosen = found.releases.shuffled(drawRandom).take(tuning.releasesPerArtist)
        val lists = coroutineScope { chosen.map { release -> async { catalog.tracks(release) } }.awaitAll() }
        if (lists.all { it == null }) return null
        // Only the artist's own releases: a compilation or soundtrack they appear on is dated by
        // itself, not by their song. Then only their own tracks (a split release has others'). A
        // single's song is usually on the album too; the first copy is enough.
        return lists
            .filter { it != null && isCredited(name, it.artists) }
            .flatMap { it!!.tracks }
            .filter { isCredited(name, it) }
            .map { CatalogTrack(artist = name, title = it.title, durationSeconds = it.durationSeconds, match = it) }
            .distinctBy { TrackKey.of(it.artist, it.title) }
    }

    private suspend fun awaitNewerThan(version: Int) {
        snapshot.first { it.version > version }
    }

    // ---- Expansion ----

    /**
     * Cold start (§4.8): the latest scrobbles, the deep library chart and the station's first data
     * (one chart; Discovery also a few neighbours), enough to draw the first track. The full expansion
     * then continues in the background.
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
        val chartSeeded = station.kind == StationKind.LIBRARY || station.kind == StationKind.MIX || station.kind == StationKind.DISCOVERY
        coroutineScope {
            val recent = async { source.recentTracks(recentSince(), maxPages = 1) }
            val library = async { source.topArtists(LastfmPeriod.OVERALL, tuning.libraryChartLimit) }
            val chart = async { if (chartSeeded) source.topArtists(COLD_START_PERIOD, tuning.topArtistsPerPeriod) else null }
            recent.await()?.let { addRecent(it) }
            library.await()?.let { addLibrary(it) }
            chart.await()?.let { charts[COLD_START_PERIOD] = it }
        }
        rebuildProfile()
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
            StationKind.DISCOVERY -> {
                // The opener is new with probability d like any slot, so a few neighbours come first, and
                // listener counts for the strongest. L_ref waits for the expansion; until then α is neutral.
                fetchSimilar(expandRandom.pickSeeds(seedWeights, tuning.coldStartSeeds, firstHop.keys), firstHop)
                fetchStats(budget = tuning.fetchChunk, withReference = false)
            }
            StationKind.LIBRARY, StationKind.MIX -> Unit
        }
        // Released filter: an artist is drawable once the catalogue shows it has releases in range.
        checkReleases(limit = tuning.fetchChunk)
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
            val libraryCall = async { source.libraryArtists(tuning.libraryChartLimit, tuning.libraryChartPages) }

            for ((period, chart) in chartCalls.awaitAll()) if (chart != null) charts[period] = chart
            libraryCall.await()?.let { addLibrary(it) }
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
        checkReleases(limit = tuning.releaseChecksPerRound)
        Logger.d(TAG, "Station ${station.kind} expanded: ${snapshot.value.pool.size} candidates")
    }

    /** One more round when the pool runs dry (§4.6): new seeds, the next second hop, a bigger pre-cut. */
    private suspend fun refill(): Boolean =
        expandMutex.withLock {
            if (rounds >= tuning.maxRefillRounds) return@withLock false
            rounds++
            expandGraph()
            fetchStats()
            checkReleases(limit = tuning.releaseChecksPerRound)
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
            checkReleases(limit = tuning.earlyStatsArtists)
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
    private suspend fun fetchStats(
        budget: Int = precutBudget(),
        withReference: Boolean = true,
    ) {
        val reference = if (withReference) referenceKeys() else emptyList()
        val wanted = (precutKeys(currentScores(), budget) + reference).distinct().filter { it !in statsRequested }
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
        knownPlays = HashMap(libraryPlays).apply { for ((key, plays) in profile.plays) this[key] = maxOf(this[key] ?: 0L, plays) }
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
        checkReleases(limit = tuning.earlyStatsArtists)
    }

    /** The Tag station's artists, strongest first (§2 Tag). An unknown tag leaves the station empty. */
    private suspend fun loadTagArtists() {
        val artists = source.tagTopArtists(requireNotNull(station.seedTag), tuning.tagArtistLimit) ?: return
        for (name in artists) names.getOrPut(ArtistKey.of(name)) { name }
        seedWeights = tagSeedWeights(artists, tuning.tagRankExponent)
    }

    private fun addLibrary(artists: List<ArtistPlays>) {
        for (artist in artists) {
            if (artist.plays <= 0) continue
            val key = ArtistKey.of(artist.name)
            libraryPlays[key] = maxOf(libraryPlays[key] ?: 0L, artist.plays)
        }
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
    ) = precut(scores, knownPlays, tuning.knownMinPlays, budget, station.newShare)

    /** The pre-cut grows with each refill round (§4.6). */
    private fun precutBudget() = tuning.popularityPrecut * (rounds + 1)

    private fun referenceKeys() =
        profile.weights.keys
            .sortedWith(byScoreDescending(profile.weights))
            .take(tuning.referenceArtistCount)

    private fun reference() = referenceListeners(referenceKeys().mapNotNull { stats[it]?.listeners })

    /** Pre-cut artists whose familiarity is known, with s'(c): the pool before the Released filter. */
    private fun drawable(): List<Candidate> {
        val scores = currentScores()
        return buildPool(precutKeys(scores), scores, knownPlays, stats, names, reference(), station.popularityAlpha, tuning)
    }

    /**
     * Released filter: checks the strongest drawable artists not checked yet against the catalogue, at
     * most [limit] of them, until [RadioTuning.releaseEligibleTarget] per round have passed. A check is
     * the artist's Last.fm top tracks (cached, and needed to verify the catalogue artist) plus a few
     * catalogue requests, [RadioTuning.fetchChunk] artists at a time.
     */
    private suspend fun checkReleases(limit: Int) {
        val years = releaseYears ?: return
        val target = tuning.releaseEligibleTarget * (rounds + 1)
        val unchecked =
            drawable()
                .sortedByDescending { it.adjustedScore }
                .filterNot { blocked().blocksArtist(it.name) }
                .map { it.artist }
                .filter { it !in releaseChecks }
                .take(limit)
        for (chunk in unchecked.chunked(tuning.fetchChunk)) {
            if (releaseChecks.values.count { it != null } >= target) break
            val results = coroutineScope { chunk.map { key -> async { key to lookUpReleases(key, years) } }.awaitAll() }
            for ((key, found) in results) releaseChecks[key] = found
            publish()
        }
    }

    /** The artist's releases in [years], or null to leave it out (never guess which artist it is). */
    private suspend fun lookUpReleases(
        key: ArtistKey,
        years: IntRange,
    ): ArtistReleases? {
        val catalog = catalog ?: return null
        val name = nameOf(key)
        val top = source.artistTopTracks(name, tuning.tracksPerArtist) ?: return null
        val found = catalog.artists(name) ?: return null
        val artist = verifiedArtist(name, found, top.map { it.title }) ?: return null
        val releases = releasesIn(artist.releases, years, tuning)
        if (releases.isEmpty()) return null
        val ranks = HashMap<TrackKey, Int>()
        top.forEachIndexed { rank, track -> ranks.getOrPut(TrackKey.of(name, track.title)) { rank } }
        return ArtistReleases(artist, releases, ranks)
    }

    private fun publish(complete: Boolean = false) {
        val drawable = drawable()
        val releases = buildMap { for ((key, found) in releaseChecks) if (found != null) put(key, found) }
        snapshot.value =
            Snapshot(
                version = snapshot.value.version + 1,
                pool = if (releaseYears == null) drawable else drawable.filter { it.artist in releases },
                neighbours = neighbourIndex(firstHop + secondHop),
                recentScrobbles = recentScrobbles.toSet(),
                myTrackPlays = myTrackPlays.toMap(),
                lovedTracks = lovedTracks.toSet(),
                referenceListeners = reference(),
                releases = releases,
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
        /** Released filter: the artists that passed, with their releases in range. */
        val releases: Map<ArtistKey, ArtistReleases>,
        val complete: Boolean,
    ) {
        companion object {
            val EMPTY = Snapshot(0, emptyList(), emptyMap(), emptySet(), emptyMap(), emptySet(), null, emptyMap(), false)
        }
    }
}
