package org.simpmusic.lastfmradio.preview

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toPath
import org.simpmusic.lastfmradio.api.LastfmPeriod
import org.simpmusic.lastfmradio.api.LastfmReadClient
import org.simpmusic.lastfmradio.api.LastfmReadConfig
import org.simpmusic.lastfmradio.engine.BalanceReport
import org.simpmusic.lastfmradio.engine.Familiarity
import org.simpmusic.lastfmradio.engine.RadioDataSource
import org.simpmusic.lastfmradio.engine.RadioPick
import org.simpmusic.lastfmradio.engine.RadioTuning
import org.simpmusic.lastfmradio.engine.StationConfig
import org.simpmusic.lastfmradio.engine.StationKind
import org.simpmusic.lastfmradio.engine.balanceReport
import org.simpmusic.lastfmradio.session.LastfmRadioDataSource
import org.simpmusic.lastfmradio.session.RadioSession
import org.simpmusic.lastfmradio.session.genresOf
import org.simpmusic.lastfmradio.session.nearbyGenresOf
import java.io.File
import java.util.Properties
import kotlin.random.Random
import kotlin.system.exitProcess

private const val USAGE = """Usage: ./gradlew :lastfmRadio:previewStation --args="--user <name> --station library|mix|discovery|similar|tag [options]"
  --artist <name>   seed artist, required for --station similar
  --tag <tag>       Last.fm tag, required for --station tag (quote it if it has spaces)
  --n <count>       picks to print (default 50)
  --new <d>         Familiar ↔ New, 0..1 (default: the station's preset)
  --alpha <α>       Popular ↔ Niche, 0..0.6 (default 0.25)
  --tau <τ>         Focused ↔ Varied, 0.5..2 (default 1)
  --seed <long>     fix the random seed to compare settings on the same draw"""

/**
 * Station preview (SPEC §6.2): runs one station against live Last.fm and prints the picks and a
 * balance report. The API key comes from local.properties; the Gradle task passes its path in
 * `lfm.localProperties` and a cache directory in `lfm.cacheDir`, so reruns mostly hit the cache.
 */
fun main(args: Array<String>) {
    val options = parseArgs(args) ?: run {
        System.err.println(USAGE)
        exitProcess(2)
    }
    val apiKey = readApiKey()
    if (apiKey.isNullOrBlank()) {
        System.err.println("LASTFM_API_KEY is empty in local.properties; the preview needs a working key (SPEC §7).")
        exitProcess(1)
    }
    val cacheDir = System.getProperty("lfm.cacheDir")?.toPath()
    val client = LastfmReadClient.create(LastfmReadConfig(apiKey), cacheDir, FileSystem.SYSTEM)
    val source = LastfmRadioDataSource(client, options.user)
    val output = runBlocking { previewStation(source, options.station, options.count, Random(options.seed)) }
    println(output)
    exitProcess(0)
}

internal data class PreviewOptions(
    val user: String,
    val station: StationConfig,
    val count: Int,
    val seed: Long,
)

/** Runs [station] to completion and renders the picks and the balance report as plain text. */
internal suspend fun previewStation(
    source: RadioDataSource,
    station: StationConfig,
    count: Int,
    random: Random,
    tuning: RadioTuning = RadioTuning(),
): String =
    coroutineScope {
        // A Tag preview also shows the genres the picker would offer, to check the stoplist on real tags.
        val genres =
            if (station.kind == StationKind.TAG) {
                source.topArtists(LastfmPeriod.OVERALL, tuning.topArtistsPerPeriod)?.let { source.genresOf(it, tuning) }
            } else {
                null
            }
        val nearby =
            genres?.let { own ->
                source.libraryArtists(tuning.libraryChartLimit, tuning.libraryChartPages)?.let { source.nearbyGenresOf(it, own, tuning) }
            }
        val session = RadioSession(station, source, this, tuning, random)
        val started = System.nanoTime()
        session.prepare()
        val expandMillis = (System.nanoTime() - started) / 1_000_000
        val picks = mutableListOf<RadioPick>()
        while (picks.size < count) {
            val batch = session.nextPicks(minOf(tuning.batchSize, count - picks.size))
            if (batch.isEmpty()) break
            picks += batch
        }
        val pool = session.pool
        val reference = session.referenceListeners
        buildString {
            appendLine(describe(station))
            genres?.let { appendLine("Your genres: ${it.joinToString(", ").ifEmpty { "(none)" }}") }
            nearby?.let { appendLine("Nearby genres: ${it.joinToString(", ").ifEmpty { "(none)" }}") }
            appendLine(
                "Pool: ${pool.size} artists (${pool.count { it.familiarity == Familiarity.KNOWN }} known, " +
                    "${pool.count { it.familiarity == Familiarity.NEW }} new) · L_ref ${reference?.let(::compact) ?: "?"} · " +
                    "expanded in ${expandMillis / 1000.0} s",
            )
            appendLine()
            appendLine(String.format("%4s  %-60s  %-5s  %8s  %9s", "#", "artist – track", "", "s'", "listeners"))
            picks.forEachIndexed { i, pick ->
                appendLine(
                    String.format(
                        "%4d  %-60s  %-5s  %8.4f  %9s",
                        i + 1,
                        "${pick.artist} – ${pick.title}".take(60),
                        if (pick.familiarity == Familiarity.NEW) "new" else "known",
                        pick.score,
                        pick.listeners?.let(::compact) ?: "?",
                    ),
                )
            }
            if (picks.size < count) appendLine("(station stopped after ${picks.size} picks)")
            appendLine()
            append(render(balanceReport(picks, reference, tuning.artistSpacing), tuning))
        }
    }

private fun describe(station: StationConfig) =
    buildString {
        append("Station ${station.kind.name.lowercase()}")
        (station.seedArtist ?: station.seedTag)?.let { append(" (\"$it\")") }
        append(" · d ${station.newShare} · α ${station.popularityAlpha} · τ ${station.temperature}")
    }

internal fun render(
    report: BalanceReport,
    tuning: RadioTuning,
): String =
    buildString {
        appendLine("Balance (${report.picks} picks)")
        appendLine(String.format("  distinct artists      %d", report.distinctArtists))
        appendLine(String.format("  artist entropy        %.2f bits (evenness %.2f)", report.artistEntropyBits, report.evenness))
        appendLine(String.format("  share new             %.0f %%", report.newShare * 100))
        appendLine(String.format("  top-artist share      %.1f %%", report.topArtistShare * 100))
        appendLine("  median listeners/L_ref ${report.medianListenersRatio?.let { String.format("%.2f", it) } ?: "?"}")
        appendLine("  spacing violations    ${report.spacingViolations} (window ${tuning.artistSpacing})")
        append("  track repeats         ${report.trackRepeats}")
    }

private fun compact(n: Number): String {
    val v = n.toDouble()
    return when {
        v >= 1e6 -> String.format("%.1fM", v / 1e6)
        v >= 1e3 -> String.format("%.0fk", v / 1e3)
        else -> String.format("%.0f", v)
    }
}

internal fun parseArgs(args: Array<String>): PreviewOptions? {
    val values = mutableMapOf<String, String>()
    var i = 0
    while (i < args.size) {
        val key = args[i].removePrefix("--")
        if (!args[i].startsWith("--") || i + 1 >= args.size) return null
        values[key] = args[i + 1]
        i += 2
    }
    val user = values["user"] ?: return null
    val kind =
        when (values["station"]?.lowercase()) {
            "library" -> StationKind.LIBRARY
            "mix" -> StationKind.MIX
            "discovery" -> StationKind.DISCOVERY
            "similar" -> StationKind.SIMILAR_ARTIST
            "tag" -> StationKind.TAG
            else -> return null
        }
    val station =
        runCatching {
            StationConfig(
                kind = kind,
                newShare = values["new"]?.toDouble() ?: StationConfig.defaultNewShare(kind),
                popularityAlpha = values["alpha"]?.toDouble() ?: StationConfig.DEFAULT_ALPHA,
                temperature = values["tau"]?.toDouble() ?: StationConfig.DEFAULT_TEMPERATURE,
                seedArtist = values["artist"],
                seedTag = values["tag"],
            )
        }.getOrElse {
            System.err.println(it.message)
            return null
        }
    return PreviewOptions(
        user = user,
        station = station,
        count = values["n"]?.toIntOrNull() ?: 50,
        seed = values["seed"]?.toLongOrNull() ?: System.nanoTime(),
    )
}

private fun readApiKey(): String? {
    val path = System.getProperty("lfm.localProperties") ?: return null
    val file = File(path)
    if (!file.isFile) return null
    val properties = Properties()
    file.reader().use { properties.load(it) }
    return properties.getProperty("LASTFM_API_KEY")?.trim()
}
