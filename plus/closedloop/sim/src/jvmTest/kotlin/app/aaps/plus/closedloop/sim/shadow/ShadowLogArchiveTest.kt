package app.aaps.plus.closedloop.sim.shadow

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

class ShadowLogArchiveTest {

    @TempDir
    lateinit var directory: File

    private fun file(name: String, text: String) = File(directory, name).apply { parentFile.mkdirs(); writeText(text) }
    private fun gzip(text: String) = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).bufferedWriter().use { it.write(text) } }.toByteArray()

    private fun read(path: File = directory, window: Int = 512, maxLineLength: Int = 1 shl 20): Pair<List<Int>, ShadowIngest> =
        ShadowLogArchive(path, window, maxLineLength).use { archive ->
            val cycles = archive.records().map { ((it.timestampMs - START) / (5 * MINUTE)).toInt() }.toList()
            cycles to archive.ingest()
        }

    @Test
    fun `files are merged by time, whatever their names, and overlaps count once`() {
        file("a.ndjson", ndjson(record(6), record(7), record(8)))
        file("b.ndjson", ndjson(record(0), record(2), record(4), record(6)))
        File(directory, "old").mkdirs()
        File(directory, "old/c.ndjson.gz").writeBytes(gzip(ndjson(record(1), record(2), record(3), record(20))))
        file("notes.txt", "not a log")
        file(".hidden.ndjson", "not a log")

        val (cycles, ingest) = read()
        assertThat(cycles).containsExactly(0, 1, 2, 3, 4, 6, 7, 8, 20).inOrder()
        assertThat(ingest).isEqualTo(ShadowIngest(files = 3, duplicates = 2))
    }

    @Test
    fun `of two records with one timestamp the first file's is kept, and a difference is reported`() {
        file("a.ndjson", ndjson(record(0), record(1, shadow = shadow(rate = 2.0))))
        file("b.ndjson", ndjson(record(0), record(1, shadow = shadow(rate = 3.0))))
        ShadowLogArchive(directory).use { archive ->
            assertThat(archive.records().last().shadow.rateUph).isEqualTo(2.0)
            assertThat(archive.ingest().duplicates).isEqualTo(2)
            assertThat(archive.ingest().conflictingDuplicates).isEqualTo(1)
        }
    }

    @Test
    fun `a file out of order is sorted within the window and reported beyond it`() {
        val path = file("a.ndjson", ndjson(record(2), record(0), record(1), record(4), record(3)))
        assertThat(read(path)).isEqualTo(listOf(0, 1, 2, 3, 4) to ShadowIngest(files = 1))

        val (cycles, ingest) = read(path, window = 1)
        assertThat(cycles).containsExactly(2, 4).inOrder()
        assertThat(ingest.lateRecords).isEqualTo(3)
    }

    @Test
    fun `malformed lines are counted once and located, the rest is read`() {
        file("a.ndjson", ndjson(record(0)) + "{\"torn\n" + ndjson(record(1)).replace("120.0", "NaN") + ndjson(record(2)))
        file("b.ndjson", "garbage\n".repeat(30))
        val (cycles, ingest) = read()
        assertThat(cycles).containsExactly(0, 2).inOrder()
        assertThat(ingest.malformedLines).isEqualTo(32)
        assertThat(ingest.malformedExamples).hasSize(10)
        assertThat(ingest.malformedExamples.first()).startsWith("b.ndjson:1: ")
    }

    @Test
    fun `a line too long to be a record is skipped`() {
        val path = file("a.ndjson", ndjson(record(0)) + "x".repeat(5_000) + "\n" + ndjson(record(1)).trimEnd())
        val (cycles, ingest) = read(path, maxLineLength = 4_000)
        assertThat(cycles).containsExactly(0, 1).inOrder()
        assertThat(ingest.malformedExamples).containsExactly("a.ndjson:2: the line is too long")
    }

    @Test
    fun `a damaged file gives what can be read and is named`() {
        val packed = gzip(ndjson(*Array(2_000) { record(it) }))
        File(directory, "a.ndjson.gz").writeBytes(packed.copyOf(packed.size / 2))
        File(directory, "b.ndjson.gz").writeText("no gzip at all")
        file("c.ndjson", ndjson(record(3_000)))
        val (cycles, ingest) = read()
        assertThat(cycles.size).isGreaterThan(500)
        assertThat(cycles).isInStrictOrder()
        assertThat(cycles.last()).isEqualTo(3_000)
        assertThat(ingest.damagedFiles.map { it.substringBefore(':') }).containsExactly("a.ndjson.gz", "b.ndjson.gz")
    }

    @Test
    fun `a place without logs is refused`() {
        assertThrows<IllegalArgumentException> { ShadowLogArchive(directory) }
        assertThrows<IllegalArgumentException> { ShadowLogArchive(File(directory, "missing")) }
    }
}
