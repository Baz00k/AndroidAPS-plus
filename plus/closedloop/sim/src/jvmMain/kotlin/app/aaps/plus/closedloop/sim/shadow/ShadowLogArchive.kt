package app.aaps.plus.closedloop.sim.shadow

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.Reader
import java.util.PriorityQueue
import java.util.zip.GZIPInputStream

/**
 * The shadow logs in a file or a directory and the folders below it, `.ndjson` or `.ndjson.gz`, read as one log.
 *
 * Files are merged by time and may overlap, as rotated logs and repeated exports do. Only those that overlap are open
 * at once, each with [reorderWindow] records in memory, within which a file may be out of order.
 */
class ShadowLogArchive(path: File, private val reorderWindow: Int = 512, private val maxLineLength: Int = 1 shl 20) : Closeable {

    val files: List<File>

    private val root = if (path.isDirectory) path else path.absoluteFile.parentFile
    private val open = mutableSetOf<Source>()
    private var started = false

    private var malformedLines = 0L
    private val malformedExamples = mutableListOf<String>()
    private var duplicates = 0L
    private var conflictingDuplicates = 0L
    private var lateRecords = 0L
    private val damagedFiles = mutableListOf<String>()

    init {
        require(reorderWindow > 0 && maxLineLength > 0)
        require(path.exists()) { "No such file or directory: $path" }
        // Of a log that is there both packed and unpacked, as after an interrupted rotation, the records count once anyway.
        files = if (path.isFile) listOf(path) else path.walkTopDown().filter { it.isFile && LOG_NAME.matches(it.name) }.sortedBy { it.path }.toList()
        require(files.isNotEmpty()) { "$path holds no .ndjson or .ndjson.gz file" }
    }

    /** Every cycle once, in chronological order. Of records with the same timestamp, the one in the first file by path is kept. */
    fun records(): Sequence<ShadowCycleRecord> {
        check(!started) { "The archive has been read already" }
        started = true
        return merged().constrainOnce()
    }

    /** Complete once [records] has been read to its end. */
    fun ingest() = ShadowIngest(files.size, malformedLines, malformedExamples.toList(), duplicates, conflictingDuplicates, lateRecords, damagedFiles.toList())

    override fun close() {
        open.toList().forEach(Source::close)
    }

    private fun merged(): Sequence<ShadowCycleRecord> = sequence {
        val waiting = ArrayDeque(files.mapIndexed { index, file -> Waiting(index, file, startOf(index, file)) }.sortedWith(compareBy({ it.startMs }, { it.index })))
        val sources = PriorityQueue<Source>(compareBy({ it.head!!.timestampMs }, { it.index }))
        var last: ShadowCycleRecord? = null
        while (true) {
            while (waiting.isNotEmpty() && (sources.isEmpty() || waiting.first().startMs <= sources.peek().head!!.timestampMs)) {
                val next = waiting.removeFirst()
                val source = Source(next.index, next.file, counting = true)
                if (source.head != null) sources.add(source)
            }
            val source = sources.poll() ?: break
            val record = source.take()
            if (source.head != null) sources.add(source)
            val previous = last
            when {
                previous == null || record.timestampMs > previous.timestampMs -> {
                    last = record
                    yield(record)
                }

                record.timestampMs == previous.timestampMs -> {
                    duplicates++
                    if (record != previous) conflictingDuplicates++
                }

                else -> lateRecords++
            }
        }
    }

    private class Waiting(val index: Int, val file: File, val startMs: Long)

    /** A file without a single record is due at once, so that its malformed lines are counted. */
    private fun startOf(index: Int, file: File): Long = Source(index, file, counting = false).use { it.head?.timestampMs ?: Long.MIN_VALUE }

    /** Closes itself at the end of its file. [counting] is off for a look ahead, which would count everything twice. */
    private inner class Source(val index: Int, private val file: File, private val counting: Boolean) : Closeable {

        private val name = file.relativeToOrSelf(root).path
        private val reader: Reader? = try {
            reader(file)
        } catch (e: IOException) {
            damaged(e)
            null
        }
        private val lines = ShadowLogCodec.read(rawLines()).iterator()
        private val window = PriorityQueue<IndexedValue<ShadowCycleRecord>>(compareBy({ it.value.timestampMs }, { it.index }))
        private var position = 0

        val head: ShadowCycleRecord? get() = window.peek()?.value

        init {
            open += this
            while (window.size < reorderWindow && readOne()) Unit
        }

        fun take(): ShadowCycleRecord = window.remove().value.also { readOne() }

        private fun readOne(): Boolean {
            while (lines.hasNext()) {
                when (val line = lines.next()) {
                    is ShadowLine.Cycle -> return window.add(IndexedValue(position++, line.record))

                    is ShadowLine.Malformed -> if (counting) {
                        malformedLines++
                        if (malformedExamples.size < MAX_EXAMPLES) malformedExamples += "$name:${line.number}: ${line.reason}"
                    }
                }
            }
            close()
            return false
        }

        /** What was read before the damage counts: a log cut short by a crash is still a log. */
        private fun rawLines(): Sequence<String?> = sequence {
            if (reader == null) return@sequence
            while (true) {
                val line = try {
                    readLine(reader)
                } catch (e: IOException) {
                    damaged(e)
                    break
                }
                if (line === END) break
                yield(line.text)
            }
        }

        private fun damaged(e: IOException) {
            if (counting) damagedFiles += "$name: ${e.message ?: e.javaClass.simpleName}"
        }

        override fun close() {
            open -= this
            reader?.close()
        }
    }

    private class RawLine(val text: String?)

    /** As `BufferedReader.readLine`, except that a line over [maxLineLength] is skipped without being held in memory. */
    private fun readLine(reader: Reader): RawLine {
        val text = StringBuilder()
        var tooLong = false
        var c = reader.read()
        if (c < 0) return END
        while (c >= 0 && c != '\n'.code) {
            if (text.length < maxLineLength) text.append(c.toChar()) else tooLong = true
            c = reader.read()
        }
        return RawLine(if (tooLong) null else text.toString())
    }

    companion object {

        private const val MAX_EXAMPLES = 10
        private val LOG_NAME = Regex("""[^.].*\.ndjson(?:\.gz)?""", RegexOption.IGNORE_CASE)
        private val END = RawLine(null)

        private fun reader(file: File): Reader {
            val raw = file.inputStream().buffered()
            return try {
                (if (file.name.endsWith(".gz", ignoreCase = true)) GZIPInputStream(raw) else raw).bufferedReader()
            } catch (e: IOException) {
                raw.close()
                throw e
            }
        }
    }
}
