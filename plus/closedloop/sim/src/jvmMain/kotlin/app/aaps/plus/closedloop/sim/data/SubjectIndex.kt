package app.aaps.plus.closedloop.sim.data

import java.io.File
import java.io.RandomAccessFile

/**
 * Finds each subject's rows in delimited files that hold everybody's. The files are read through once and only byte
 * ranges are kept, so tables of many GB need neither memory nor a sorted copy of patient data on disk.
 */
internal class SubjectIndex(private val files: List<File>, private val delimiter: Char, idColumn: String) {

    private class Ranges {

        var starts = LongArray(4)
        var ends = LongArray(4)
        var size = 0

        fun add(start: Long, end: Long) {
            if (size > 0 && ends[size - 1] == start) {
                ends[size - 1] = end
                return
            }
            if (size == starts.size) {
                starts = starts.copyOf(size * 2)
                ends = ends.copyOf(size * 2)
            }
            starts[size] = start
            ends[size++] = end
        }
    }

    private val headers = files.map { file -> file.bufferedReader().use { it.readLine().orEmpty() } }
    private val ranges: List<Map<String, Ranges>> = files.mapIndexed { i, file ->
        val column = headers[i].removePrefix("\uFEFF").split(delimiter).map { it.trim() }.indexOf(idColumn)
        require(column >= 0) { "No column $idColumn in ${file.name}" }
        scan(file, column)
    }

    val subjectIds: Set<String> = ranges.flatMapTo(mutableSetOf()) { it.keys }

    /** The rows of [subjectId], one table per file that has any. */
    fun tables(subjectId: String): List<DelimitedTable> = files.indices.mapNotNull { i ->
        ranges[i][subjectId]?.let { DelimitedTable(headers[i], delimiter, lines(files[i], it)) }
    }

    private fun lines(file: File, ranges: Ranges): Sequence<String> = sequence {
        RandomAccessFile(file, "r").use { input ->
            for (i in 0 until ranges.size) {
                input.seek(ranges.starts[i])
                val bytes = ByteArray(Math.toIntExact(ranges.ends[i] - ranges.starts[i]))
                input.readFully(bytes)
                yieldAll(String(bytes, Charsets.UTF_8).lineSequence())
            }
        }
    }

    private fun scan(file: File, idColumn: Int): Map<String, Ranges> {
        val found = HashMap<String, Ranges>()
        val buffer = ByteArray(1 shl 20)
        val separator = delimiter.code.toByte()
        val id = ByteArray(64)
        var idLength = 0
        var column = 0
        var position = 0L
        var lineStart = 0L
        var isHeader = true
        // Neighbouring rows mostly belong to one subject, which saves building a string for each.
        val lastId = ByteArray(64)
        var lastLength = -1
        var last: Ranges? = null

        fun endLine(end: Long) {
            if (!isHeader && end > lineStart && idLength > 0) {
                val same = idLength == lastLength && (0 until idLength).all { id[it] == lastId[it] }
                val target = if (same) last else String(id, 0, idLength, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }?.let { found.getOrPut(it, ::Ranges) }
                if (!same) {
                    id.copyInto(lastId, 0, 0, idLength)
                    lastLength = idLength
                    last = target
                }
                target?.add(lineStart, end)
            }
            isHeader = false
            lineStart = end
            idLength = 0
            column = 0
        }

        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                for (i in 0 until read) {
                    val b = buffer[i]
                    position++
                    when {
                        b == '\n'.code.toByte() -> endLine(position)
                        b == separator -> column++
                        column == idColumn && b != '\r'.code.toByte() && b != '"'.code.toByte() -> {
                            require(idLength < id.size) { "The subject column of ${file.name} is not an id" }
                            id[idLength++] = b
                        }
                    }
                }
            }
        }
        endLine(position)
        return found
    }
}
