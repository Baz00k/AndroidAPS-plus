package app.aaps.plus.closedloop.sim.data

import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.DAY
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.MINUTE
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.NOW
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.oneCycle
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.ZoneId
import java.util.zip.GZIPOutputStream

class LocalCorporaTest {

    @TempDir
    lateinit var root: File

    private fun file(path: String, text: String) = File(root, path).also {
        it.parentFile.mkdirs()
        if (path.endsWith(".gz")) GZIPOutputStream(it.outputStream()).use { out -> out.write(text.toByteArray()) } else it.writeText(text)
    }

    private fun entries(id: String, vararg minutes: Int) = minutes.joinToString(",", "[", "]") { """{"_id":"$id$it","type":"sgv","sgv":${100 + it},"date":${NOW + it * MINUTE}}""" }
    private fun profile(zone: String, start: String = "2024-01-01T00:00:00Z") = """[{"defaultProfile":"D","startDate":"$start","store":{"D":{"timezone":"$zone"}}}]"""

    @Test
    fun `the Data Commons layout gives one subject per member, packed and split files included`() {
        file("10000002/direct-sharing-31/entries.json.gz", entries("a", 0, 5))
        file("10000002/direct-sharing-31/entries__2.json.gz", entries("b", 10))
        file("10000002/direct-sharing-31/treatments.json.gz", """[{"eventType":"Meal Bolus","date":$NOW,"insulin":2}]""")
        file("10000002/direct-sharing-31/profile.json.gz", """[${profile("Europe/Rome").trim('[', ']')},${profile("ETC/GMT+8", "2024-05-01T00:00:00Z").trim('[', ']')}]""")
        file("9000001/9000001_entries.json", entries("c", 0))
        // Unpacked next to the original.
        file("9000001/9000001_entries.json.gz", entries("c", 0))
        file("9000001/2/entries.json", entries("d", 5))
        file("9000001/9000001_entries.json_csv/9000001_entries.json.csv", "x,y")
        file("notes.txt", "x")
        file("10000003/direct-sharing-396/BgReadings.json", "[]")

        val corpus = LocalCorpora.open(root, null)
        assertThat(corpus.subjectIds).containsExactly("9000001", "10000002").inOrder()
        with(corpus.load("10000002")) {
            assertThat(glucose.map { it.value }).containsExactly(100.0, 105.0, 110.0).inOrder()
            assertThat(boluses).hasSize(1)
            assertThat(zoneId).isEqualTo("Etc/GMT+8")
            assertThat(readerGaps.map { it.kind }).doesNotContain(DataGapKind.TIME_ZONE_ASSUMED)
        }
        with(corpus.load("9000001")) {
            assertThat(glucose).hasSize(2)
            assertThat(readerGaps.map { it.kind }).doesNotContain(DataGapKind.DUPLICATES_DROPPED)
            assertThat(zoneId).isEqualTo("UTC")
            assertThat(readerGaps.map { it.kind }).contains(DataGapKind.TIME_ZONE_ASSUMED)
        }
    }

    @Test
    fun `one person's export is a corpus of one, in this machine's zone unless told otherwise`() {
        file("entries.json", entries("a", 0, 5))
        file("devicestatus.json", "[]")
        val corpus = LocalCorpora.open(root, null)
        assertThat(corpus.subjectIds).containsExactly(root.canonicalFile.name)
        assertThat(corpus.load(corpus.subjectIds.single()).zoneId).isEqualTo(ZoneId.systemDefault().id)
        val named = LocalCorpora.open(root, null, CorpusOptions(zoneId = "Asia/Tokyo"))
        assertThat(named.load(named.subjectIds.single()).zoneId).isEqualTo("Asia/Tokyo")
    }

    @Test
    fun `databases are found as files and in folders`() {
        File(root, "b").mkdirs()
        listOf("a.db", "b/androidaps.db").forEach { AapsDatabaseFixture(File(root, it)).write() }
        val corpus = LocalCorpora.open(root, null, CorpusOptions(zoneId = "UTC"))
        assertThat(corpus.subjectIds).containsExactly("a", "b").inOrder()
        assertThat(corpus.load("b").usableGlucose).hasSize(301)
        assertThat(LocalCorpora.open(File(root, "a.db"), null).subjectIds).containsExactly("a")
    }

    @Test
    fun `an exported history is found again under its own id, whatever characters that has`() {
        val ids = listOf("Loop/7", "Loop_7", "../é%", ".hidden")
        ids.forEach { LocalCorpora.export(oneCycle(), it, root) }
        assertThat(root.listFiles()!!.map { it.extension }.toSet()).containsExactly("gz")
        val corpus = LocalCorpora.open(root, null)
        assertThat(corpus.subjectIds).containsExactlyElementsIn(ids)
        assertThat(corpus.load("Loop/7").glucose).hasSize(98)
    }

    @Test
    fun `AZT1D is found from the archive's root, and MetaboNet as DuckDB partitions it`() {
        listOf(1, 2, 10).forEach { file("az/AZT1D 2025/CGM Records/Subject $it/Subject $it.csv", StudyFixtures.azt1d(300)) }
        val azt1d = LocalCorpora.open(File(root, "az"), null)
        assertThat(azt1d.subjectIds).containsExactly("1", "2", "10").inOrder()
        assertThat(azt1d.load("10").source).isEqualTo(DatasetSource.AZT1D)

        file("mn/source_file=Loop/id=1/data_0.csv", StudyFixtures.metaboNet(300))
        file("mn/source_file=DCLP3/id=a%2Fb/data_0.csv", StudyFixtures.metaboNet(300))
        val metaboNet = LocalCorpora.open(File(root, "mn"), null)
        assertThat(metaboNet.subjectIds).containsExactly("DCLP3/a/b", "Loop/1").inOrder()
        assertThat(metaboNet.load("DCLP3/a/b").source).isEqualTo(DatasetSource.METABONET)
    }

    @Test
    fun `a range is read in each subject's own zone`() {
        listOf("east" to "Asia/Tokyo", "west" to "America/New_York").forEach { (id, zone) ->
            file("$id/entries.json", entries(id, *(-1440..1440 step 60).toList().toIntArray()))
            file("$id/profile.json", profile(zone))
        }
        val corpus = LocalCorpora.open(root, null, CorpusOptions(from = "2024-06-15", to = "2024-06-16"))
        assertThat(corpus.load("east").windowStartMs).isEqualTo(NOW - 21 * 60 * MINUTE)
        assertThat(corpus.load("west").windowStartMs).isEqualTo(NOW - 8 * 60 * MINUTE)
        assertThat(corpus.load("west").run { windowEndMs - windowStartMs }).isEqualTo(DAY)
        assertThrows<IllegalArgumentException> { CorpusOptions(from = "yesterday") }
    }

    @Test
    fun `an unknown or ambiguous directory is refused`() {
        assertThat(assertThrows<IllegalArgumentException> { LocalCorpora.open(root, null) }).hasMessageThat().contains("--format")
        assertThat(assertThrows<IllegalArgumentException> { LocalCorpora.open(root, CorpusFormat.AZT1D) }).hasMessageThat().contains("no azt1d")
        file("p/entries.json", entries("a", 0))
        LocalCorpora.export(oneCycle(), "q", root)
        assertThat(assertThrows<IllegalArgumentException> { LocalCorpora.open(root, null) }).hasMessageThat().contains("nightscout, normalized")
        assertThat(LocalCorpora.open(root, CorpusFormat.NIGHTSCOUT).subjectIds).containsExactly("p")
    }

    @Test
    fun `a stray file beside the members does not make them one person`() {
        file("10000002/entries.json", entries("a", 0))
        file("10000003/entries.json", entries("b", 0))
        file("failed-entries.json", "[]")
        file("entries.txt", "x")
        assertThat(LocalCorpora.open(root, null).subjectIds).containsExactly("10000002", "10000003").inOrder()
    }

    @Test
    fun `one member's directory is that member, not its upload folder`() {
        file("10000002/direct-sharing-31/entries.json.gz", entries("a", 0, 5))
        val corpus = LocalCorpora.open(File(root, "10000002"), null)
        assertThat(corpus.subjectIds).containsExactly("10000002")
        assertThat(corpus.load("10000002").glucose).hasSize(2)
    }

    @Test
    fun `the zone in a profile goes before the one on the command line`() {
        file("a/entries.json", entries("a", 0))
        file("a/profile.json", profile("Europe/Rome"))
        file("b/entries.json", entries("b", 0))
        val corpus = LocalCorpora.open(root, null, CorpusOptions(zoneId = "Asia/Tokyo"))
        assertThat(corpus.load("a").zoneId).isEqualTo("Europe/Rome")
        assertThat(corpus.load("b").zoneId).isEqualTo("Asia/Tokyo")
    }

    @Test
    fun `a packed twin counts once however its ending is written`() {
        file("entries.json", entries("a", 0))
        file("entries.json.gz", entries("a", 0)).renameTo(File(root, "entries.json.GZ"))
        val corpus = LocalCorpora.open(root, null)
        assertThat(corpus.load(corpus.subjectIds.single()).readerGaps.map { it.kind }).doesNotContain(DataGapKind.DUPLICATES_DROPPED)
    }

    @Test
    fun `a Loop archive without one of its tables is refused by name`() {
        for (table in listOf("CGM", "Basal", "Bolus", "Food", "Wizard")) {
            val copy = StudyFixtures.writeLoop(File(root, table), listOf(StudyFixtures.LoopPerson("7", "0", 300)))
            File(copy, "Data Tables").listFiles()!!.filter { it.name.startsWith("LOOPDevice$table") }.forEach { it.delete() }
            assertThat(assertThrows<IllegalArgumentException> { LocalCorpora.open(copy, null) }).hasMessageThat().contains("LOOPDevice$table")
        }
    }

    @Test
    fun `every Loop table may be split and written in any case, and rows without a participant belong to nobody`() {
        StudyFixtures.writeLoop(root, listOf(StudyFixtures.LoopPerson("7", "0", 300)))
        val tables = File(root, "Data Tables")
        fun moved(name: String, to: String) = File(tables, name).renameTo(File(tables, to))
        moved("LOOPDeviceBolus.txt", "loopdevicebolus1.TXT")
        moved("LOOPDeviceFood.txt", "LOOPDeviceFood2.txt")
        moved("LOOPDeviceWizard.txt", "LOOPDeviceWizard1.txt")
        File(tables, "LOOPDeviceCGM1.txt").appendText("9|9|  |2024-06-10 00:00:00|CGM|6.0|mmol/L\r\n9|9|  |2024-06-10 00:05:00|CGM|6.0|mmol/L\r\n")
        File(tables, "LOOPDeviceBasal1.txt").appendText("9|9|  |2024-06-10 00:00:00|temp|300000|1.0||\r\n")
        File(tables, "loopdevicebolus2.txt").writeText(File(tables, "loopdevicebolus1.TXT").readLines().first() + "\n9|9|7|2024-06-10 10:00:00|normal|1.0|||||\n")

        val corpus = LocalCorpora.open(root, null)
        assertThat(corpus.subjectIds).containsExactly("7")
        assertThat(corpus.load("7").boluses.map { it.amount }).containsExactly(3.0, 1.0, 3.0, 3.0).inOrder()
        assertThat(corpus.load("7").carbs).hasSize(3)
    }

    @Test
    fun `a file that is not gzip is closed again`() {
        val descriptors = File("/proc/self/fd")
        assumeTrue(descriptors.isDirectory)
        fun open(file: File) = descriptors.listFiles().orEmpty().any { runCatching { Files.readSymbolicLink(it.toPath()).toFile() == file.canonicalFile }.getOrDefault(false) }
        val entries = File(root, "a/entries.json.gz").also { it.parentFile.mkdirs() }
        val history = File(root, "b/p.ndjson.gz").also { it.parentFile.mkdirs() }
        listOf(entries, history).forEach { it.writeText("not gzip") }
        assertThrows<IOException> { LocalCorpora.open(entries.parentFile, null).load("a") }
        assertThrows<IOException> { LocalCorpora.open(history.parentFile, null).load("p") }
        assertThat(open(entries)).isFalse()
        assertThat(open(history)).isFalse()
    }

    @Test
    fun `an export replaces an older one, and leaves nothing behind when it cannot`() {
        LocalCorpora.export(oneCycle(), "p", root)
        LocalCorpora.export(oneCycle(), "p", root)
        File(root, "q.ndjson.gz/in the way").mkdirs()
        assertThrows<IOException> { LocalCorpora.export(oneCycle(), "q", root) }
        assertThat(root.list()!!.toList()).containsExactly("p.ndjson.gz", "q.ndjson.gz")
    }
}
