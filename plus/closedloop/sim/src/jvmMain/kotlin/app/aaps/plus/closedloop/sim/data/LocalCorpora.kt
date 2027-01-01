package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import kotlinx.datetime.TimeZone
import java.io.File
import java.io.Writer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.ZoneId
import java.util.Locale
import java.util.zip.GZIPOutputStream

enum class CorpusFormat(val option: String) {
    NIGHTSCOUT("nightscout"), AAPS_DATABASE("aaps-db"), NORMALIZED("normalized"), AZT1D("azt1d"), JAEB_LOOP("jaeb-loop"), METABONET("metabonet")
}

/**
 * [zoneId] is for histories that name none. [from] and [to] are ISO times; without an offset they are read in each
 * subject's own zone.
 */
data class CorpusOptions(
    val zoneId: String? = null,
    val from: String? = null,
    val to: String? = null,
    val entryUnits: GlucoseUnit? = null,
    val fallbackInsulin: ICfg = ICfg("assumed rapid-acting", peak = 75, dia = 5.0, concentration = 1.0)
) {

    init {
        timeOrNull("from", from, "UTC")
        timeOrNull("to", to, "UTC")
    }

    internal fun fromMs(zoneId: String) = timeOrNull("from", from, zoneId)
    internal fun toMs(zoneId: String) = timeOrNull("to", to, zoneId)

    private fun timeOrNull(name: String, text: String?, zoneId: String): Long? = text?.let {
        val full = if (it.contains('T', ignoreCase = true)) it else "${it}T00:00"
        requireNotNull(parseTimeOrNull(full, TimeZone.of(zoneId))) { "--$name is not a time: '$it'" }
    }
}

/** Opens the histories in a local file or directory as a [DatasetCorpus]. */
object LocalCorpora {

    private const val NORMALIZED_SUFFIX = ".ndjson"

    /** With [format] null, the layout decides, and a directory that fits none or several is refused. */
    fun open(path: File, format: CorpusFormat?, options: CorpusOptions = CorpusOptions()): DatasetCorpus {
        require(path.exists()) { "No such file or directory: $path" }
        val chosen = format ?: CorpusFormat.entries.filter { recognises(path, it) }.let { found ->
            require(found.size == 1) {
                if (found.isEmpty()) "$path holds no layout this tool knows. Name one with --format: ${CorpusFormat.entries.joinToString { it.option }}"
                else "$path fits ${found.joinToString { it.option }}; choose one with --format"
            }
            found.single()
        }
        val corpus = when (chosen) {
            CorpusFormat.NIGHTSCOUT    -> nightscout(path, options)
            CorpusFormat.AAPS_DATABASE -> databases(path, options)
            CorpusFormat.NORMALIZED    -> normalized(path, options)
            CorpusFormat.AZT1D         -> azt1d(path, options)
            CorpusFormat.JAEB_LOOP     -> jaebLoop(path, options)
            CorpusFormat.METABONET     -> metaboNet(path, options)
        }
        require(corpus.subjectIds.isNotEmpty()) { "$path holds no ${chosen.option} histories" }
        return corpus
    }

    private fun recognises(path: File, format: CorpusFormat): Boolean = when (format) {
        CorpusFormat.NIGHTSCOUT    -> nightscoutSubjects(path).isNotEmpty()
        CorpusFormat.AAPS_DATABASE -> databaseFiles(path).isNotEmpty()
        CorpusFormat.NORMALIZED    -> normalizedFiles(path).isNotEmpty()
        CorpusFormat.AZT1D         -> azt1dFiles(path).isNotEmpty()
        CorpusFormat.JAEB_LOOP     -> File(jaebTables(path), "PtRoster.txt").isFile
        CorpusFormat.METABONET     -> metaboNetSubjects(path).isNotEmpty()
    }

    private class FileCorpus<T>(override val label: String, private val subjects: Map<String, T>, private val read: (String, T) -> HistoricalDataset) : DatasetCorpus {

        override val subjectIds = subjects.keys.sortedWith(NATURAL)
        override fun load(subjectId: String): HistoricalDataset = read(subjectId, requireNotNull(subjects[subjectId]) { "No subject '$subjectId'" })
    }

    private fun HistoricalDataset.within(options: CorpusOptions): HistoricalDataset =
        window(options.fromMs(zoneId) ?: windowStartMs, options.toMs(zoneId) ?: windowEndMs)

    private fun children(directory: File): List<File> = directory.listFiles().orEmpty().filter { !it.name.startsWith(".") }.sortedBy { it.name }

    private fun nightscoutSubjects(path: File): Map<String, File> {
        if (!path.isDirectory) return emptyMap()
        if (NightscoutExportFiles.isSinglePerson(path)) return mapOf(path.canonicalFile.name to path)
        return children(path).filter { it.isDirectory && NightscoutExportFiles.isExport(it) }.associateBy { it.name }
    }

    private fun nightscout(path: File, options: CorpusOptions): DatasetCorpus {
        val subjects = nightscoutSubjects(path)
        // This machine's zone is a fair guess for its owner's history, and none at all for other people's.
        val guess = if (subjects.size == 1) ZoneId.systemDefault().id else "UTC"
        return FileCorpus(path.name, subjects) { id, directory ->
            val export = NightscoutExportFiles.load(directory)
            val named = NightscoutExportReader.zoneIdOf(export) ?: options.zoneId
            val zone = named ?: guess
            NightscoutExportReader.read(
                export,
                NightscoutReadOptions(
                    zoneId = zone, zoneIsGuess = named == null, label = id, startMs = options.fromMs(zone), endMs = options.toMs(zone), entryUnits = options.entryUnits,
                    fallbackInsulin = options.fallbackInsulin
                )
            )
        }
    }

    private fun databaseFiles(path: File): Map<String, File> {
        if (path.isFile) return if (path.extension == "db") mapOf(path.nameWithoutExtension to path) else emptyMap()
        val own = children(path).filter { it.isFile && it.extension == "db" }.associateBy { it.nameWithoutExtension }
        val nested = children(path).filter { it.isDirectory }.mapNotNull { d -> File(d, "androidaps.db").takeIf { it.isFile }?.let { d.name to it } }
        return nested.toMap() + own
    }

    private fun databases(path: File, options: CorpusOptions): DatasetCorpus {
        val zone = options.zoneId ?: ZoneId.systemDefault().id
        val files = databaseFiles(path).ifEmpty { if (path.isFile) mapOf(path.name to path) else emptyMap() }
        return FileCorpus(path.name, files) { _, file -> AapsDatabaseReader.read(file, zone, options.fromMs(zone), options.toMs(zone), label = file.name) }
    }

    private fun normalizedFiles(path: File): Map<String, File> =
        (if (path.isFile) listOf(path) else children(path)).filter { it.isFile && it.name.removeSuffix(".gz").endsWith(NORMALIZED_SUFFIX) }
            .associateBy { decoded(it.name.removeSuffix(".gz").removeSuffix(NORMALIZED_SUFFIX)) }

    private fun normalized(path: File, options: CorpusOptions): DatasetCorpus = FileCorpus(path.name, normalizedFiles(path)) { _, file ->
        file.unpacked { it.bufferedReader().useLines(NormalizedHistoryCodec::read) }.within(options)
    }

    private val AZT1D_FOLDER = Regex("""Subject (\d+)""")

    /** From the unpacked archive, its `AZT1D 2025` folder or the `CGM Records` in it. */
    private fun azt1dFiles(path: File): Map<String, File> =
        listOf(File(path, "AZT1D 2025/CGM Records"), File(path, "CGM Records"), path).firstOrNull { it.isDirectory }?.let(::children).orEmpty()
            .filter { AZT1D_FOLDER.matches(it.name) }.mapNotNull { d -> File(d, "${d.name}.csv").takeIf { it.isFile }?.let { d.name.removePrefix("Subject ") to it } }.toMap()

    private fun azt1d(path: File, options: CorpusOptions): DatasetCorpus =
        FileCorpus(path.name, azt1dFiles(path)) { id, file -> Azt1dReader.read(file.readText(), "AZT1D subject $id").within(options) }

    private fun jaebTables(path: File): File = File(path, "Data Tables").takeIf { it.isDirectory } ?: path

    private fun jaebLoop(path: File, options: CorpusOptions): DatasetCorpus {
        val tables = jaebTables(path)
        fun index(table: String): SubjectIndex {
            val name = Regex("""LOOPDevice$table\d*\.txt""", RegexOption.IGNORE_CASE)
            val files = children(tables).filter { name.matches(it.name) }
            // Without its boluses or carbs a history would look complete and replay wrongly.
            require(files.isNotEmpty()) { "No LOOPDevice$table*.txt in $tables; the archive is incomplete" }
            return SubjectIndex(files, '|', "PtID")
        }
        val roster = DelimitedTable.of(File(tables, "PtRoster.txt").readText(), '|').rows("PtID", "PtTimezoneOffset").mapNotNull { (id, offset) -> id?.let { it to offset.finiteOrNull() } }.toMap()
        val cgm = index("CGM")
        val basal = index("Basal")
        val bolus = index("Bolus")
        val food = index("Food")
        val wizard = index("Wizard")
        // The other participants gave CGM data only.
        val subjects = (cgm.subjectIds intersect basal.subjectIds).associateWith { roster[it] }
        return FileCorpus(path.name, subjects) { id, offset ->
            JaebLoopReader.read(JaebLoopSubject(offset, cgm.tables(id), basal.tables(id), bolus.tables(id), food.tables(id), wizard.tables(id)), "Loop participant $id").within(options)
        }
    }

    /** `source_file=<study>/id=<subject>/<any>.csv`, as DuckDB partitions the Parquet file. */
    private fun metaboNetSubjects(path: File): Map<String, File> = children(path).filter { it.isDirectory && it.name.startsWith("source_file=") }.flatMap { study ->
        children(study).filter { it.isDirectory && it.name.startsWith("id=") }.map { "${decoded(study.name.removePrefix("source_file="))}/${decoded(it.name.removePrefix("id="))}" to it }
    }.toMap()

    /** Keeps an id from leaving its directory or meeting another one there. */
    private fun encoded(id: String): String = id.toByteArray().joinToString("") { b ->
        val c = b.toInt().toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_') "$c" else String.format(Locale.ROOT, "%%%02X", b)
    }

    private fun decoded(name: String): String = Regex("(?:%[0-9A-Fa-f]{2})+").replace(name) { run ->
        run.value.split('%').drop(1).map { it.toInt(16).toByte() }.toByteArray().toString(Charsets.UTF_8)
    }

    private fun metaboNet(path: File, options: CorpusOptions): DatasetCorpus = FileCorpus(path.name, metaboNetSubjects(path)) { id, directory ->
        val files = children(directory).filter { it.extension == "csv" }
        require(files.isNotEmpty()) { "No CSV file in $directory" }
        MetaboNetReader.read(files.map { DelimitedTable.of(it.readText(), ',') }, "MetaboNet $id").within(options)
    }

    /** Writes to a temporary name first, so that an interrupted export leaves no half history behind. */
    fun export(dataset: HistoricalDataset, subjectId: String, directory: File): File {
        val target = File(directory, "${encoded(subjectId)}$NORMALIZED_SUFFIX.gz")
        val partial = File(directory, "${target.name}.part")
        try {
            GZIPOutputStream(partial.outputStream().buffered()).bufferedWriter().use { out: Writer -> NormalizedHistoryCodec.write(dataset, out) }
            Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            partial.delete()
        }
        return target
    }

    /** `Subject 2` before `Subject 10`. */
    private val NATURAL = Comparator<String> { a, b ->
        val x = a.toBigIntegerOrNull()
        val y = b.toBigIntegerOrNull()
        when {
            x != null && y != null -> x.compareTo(y).takeIf { it != 0 } ?: a.compareTo(b)
            x != null -> -1
            y != null -> 1
            else -> a.compareTo(b)
        }
    }
}
