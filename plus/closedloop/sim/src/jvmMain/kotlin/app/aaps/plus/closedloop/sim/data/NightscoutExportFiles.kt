package app.aaps.plus.closedloop.sim.data

import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Finds the collections of an export by file name: `entries`, `treatments`, `devicestatus` and `profile`, as `.json` or
 * `.json.gz`, split over several files or not.
 *
 * The OpenAPS and Nightscout Data Commons hold `<member id>/direct-sharing-31/entries.json.gz` and the like, and the
 * project's own scripts unpack them to `<member id>_entries.json`:
 * github.com/danamlewis/OpenHumansDataTools `bin/unzip-split-csvify-OpenHumans-data.sh`.
 */
object NightscoutExportFiles {

    private const val MAX_DEPTH = 3
    private val COLLECTION = Regex("""(?:[A-Za-z0-9]+_)?(entries|treatments|devicestatus|profile).*\.(?:json|jsonl|ndjson)(?:\.gz)?""", RegexOption.IGNORE_CASE)

    private val UPLOAD_FOLDER = Regex("""direct-sharing-\d+""")

    /** A Java string cannot hold more, and one person's collection comes nowhere near it. */
    private const val MAX_BYTES = 1_000_000_000L

    fun isExport(directory: File): Boolean = holdsEntries(directory, MAX_DEPTH)

    /** One person's: its entries lie in [directory] itself, or in the upload folders of a Data Commons member. */
    fun isSinglePerson(directory: File): Boolean =
        holdsEntries(directory, 1) || directory.listFiles().orEmpty().any { it.isDirectory && UPLOAD_FOLDER.matches(it.name) && isExport(it) }

    private fun holdsEntries(directory: File, depth: Int) = collections(directory, depth).any { it.second == "entries" }

    /** Includes the folders below [directory], among which one person's uploads may be spread. */
    fun load(directory: File): NightscoutExport {
        require(directory.isDirectory) { "Not a directory: $directory" }
        val files = collections(directory)
        fun texts(name: String) = files.filter { it.second == name }.map { read(it.first) }
        val export = NightscoutExport(entries = texts("entries"), treatments = texts("treatments"), deviceStatus = texts("devicestatus"), profiles = texts("profile"))
        require(export.entries.isNotEmpty()) { "No entries*.json or entries*.json.gz in $directory" }
        return export
    }

    /** A file that is there both packed and unpacked counts once. */
    private fun collections(directory: File, depth: Int = MAX_DEPTH): List<Pair<File, String>> = directory.walkTopDown().maxDepth(depth).filter { it.isFile }
        .mapNotNull { file -> COLLECTION.matchEntire(file.name)?.let { file to it.groupValues[1].lowercase() } }
        .sortedBy { it.first.path }.distinctBy { it.first.path.replace(GZ_ENDING, "") }.toList()

    private fun read(file: File): String {
        val bytes = file.unpacked { it.readNBytes(MAX_BYTES.toInt() + 1) }
        require(bytes.size <= MAX_BYTES) { "${file.name} holds more than 1 GB; split it into several files" }
        return bytes.toString(Charsets.UTF_8)
    }
}

private val GZ_ENDING = Regex("\\.gz$", RegexOption.IGNORE_CASE)

/** The file itself is closed even when its gzip header is broken and no gzip stream comes to be. */
internal fun <T> File.unpacked(read: (InputStream) -> T): T = inputStream().use { raw ->
    if (GZ_ENDING.containsMatchIn(name)) GZIPInputStream(raw.buffered()).use(read) else read(raw)
}
