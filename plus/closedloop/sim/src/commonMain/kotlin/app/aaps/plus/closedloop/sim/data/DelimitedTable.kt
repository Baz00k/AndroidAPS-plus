package app.aaps.plus.closedloop.sim.data

import kotlinx.datetime.LocalDateTime

/** Delimited text with a header, read row by row. A quoted cell may hold the delimiter but no line break. */
class DelimitedTable(header: String, private val delimiter: Char, private val lines: Sequence<String>) {

    private val columns = split(header.removePrefix("\uFEFF")).map { it.orEmpty() }

    operator fun contains(column: String): Boolean = column in columns

    /** The [names] cells of every row, in that order, with null for a blank or absent cell. A missing column is refused. */
    fun rows(vararg names: String): Sequence<List<String?>> {
        val missing = names.filter { it !in columns }
        require(missing.isEmpty()) { "No column ${missing.joinToString()}; the file has ${columns.joinToString()}" }
        val indices = names.map(columns::indexOf)
        return lines.filter { it.isNotBlank() }.map { line -> split(line).let { cells -> indices.map(cells::getOrNull) } }
    }

    private fun split(line: String): List<String?> {
        val text = line.trimEnd('\r')
        if ('"' !in text) return text.split(delimiter).map(::clean)
        val cells = mutableListOf<String?>()
        val cell = StringBuilder()
        var quoted = false
        text.forEachIndexed { i, c ->
            when {
                c == '"' -> {
                    if (!quoted && i > 0 && text[i - 1] == '"') cell.append('"')
                    quoted = !quoted
                }
                c == delimiter && !quoted -> {
                    cells += clean(cell.toString())
                    cell.clear()
                }
                else -> cell.append(c)
            }
        }
        cells += clean(cell.toString())
        return cells
    }

    private fun clean(cell: String): String? = cell.trim().takeIf { it.isNotEmpty() }

    companion object {

        fun of(text: String, delimiter: Char): DelimitedTable {
            val lines = text.lineSequence()
            return DelimitedTable(lines.first(), delimiter, lines.drop(1))
        }
    }
}

internal fun String?.finiteOrNull(): Double? = this?.toDoubleOrNull()?.takeIf { it.isFinite() }

/** `2018-04-20 06:01:58`, or the same with a `T`. */
internal fun localTimeOrNull(text: String?): LocalDateTime? = text?.let { runCatching { LocalDateTime.parse(it.replace(' ', 'T')) }.getOrNull() }
