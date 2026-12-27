package app.aaps.plus.closedloop.sim.replay

import app.aaps.plus.closedloop.sim.data.AapsDatabaseFixture
import app.aaps.plus.closedloop.sim.data.StudyFixtures
import app.aaps.plus.closedloop.sim.fakes.SimTestPaths
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ReplayCliTest {

    @TempDir
    lateinit var directory: File

    private fun run(vararg args: String) = StringBuilder().also { ReplayCli.run(args.toList(), it) }.toString()

    private fun nightscoutExport(): File {
        val export = SimulatedHistory(SimulatedHistory.days(1, 1, ControllerConfig(enableSmbAlways = true)), Oref1ControllerAdapter()).export()
        val folder = File(directory, "export").apply { mkdirs() }
        File(folder, "entries.json").writeText(export.entries.single())
        File(folder, "treatments-2024.json").writeText(export.treatments.single())
        File(folder, "devicestatus.json").writeText(export.deviceStatus.single())
        return folder
    }

    @Test
    fun `a Nightscout export gives baseline and replay reports`() {
        val out = File(directory, "reports")
        run("--nightscout", nightscoutExport().path, "--zone", "UTC", "--smb-always", "--replay", "--out", out.path)

        assertThat(out.list()!!.toList()).containsExactly("baseline.md", "baseline.json", "replay.md", "replay.json")
        assertThat(File(out, "baseline.md").readText()).contains("ATTD sufficiency (14 days at 70% active): **NOT met**")
        assertThat(File(out, "replay.md").readText()).contains("NON-COUNTERFACTUAL")
    }

    @Test
    fun `a database copy gives reports, and a range narrows them`() {
        val file = File(directory, "androidaps.db")
        AapsDatabaseFixture(file).write()
        val text = run("--aaps-db", file.path, "--zone", "UTC", "--from", "2024-06-15T14:00", "--to", "2024-06-16", "--replay", "--dyn-isf")
        assertThat(text).contains("2024-06-15 14:00 to 2024-06-16 00:00 (UTC)")
        assertThat(text).contains("| Dynamic ISF | true |")
    }

    @Test
    fun `lower-case times and an IOB limit of zero are accepted`() {
        val file = File(directory, "androidaps.db")
        AapsDatabaseFixture(file).write()
        val text = run("--aaps-db", file.path, "--zone", "UTC", "--from", "2024-06-15t14:00", "--to", "2024-06-16T00:00z", "--replay", "--max-iob", "0")
        assertThat(text).contains("2024-06-15 14:00 to 2024-06-16 00:00 (UTC)")
    }

    @Test
    fun `reports may not be written into a git checkout`() {
        val inside = File(SimTestPaths.resolveResDir(), "never-created")
        val error = assertThrows<IllegalArgumentException> { run("--nightscout", nightscoutExport().path, "--out", inside.path) }
        assertThat(error).hasMessageThat().contains("inside the git checkout")
        assertThat(inside.exists()).isFalse()
    }

    private fun corpus(): File {
        listOf(1, 2, 3).forEach { n -> File(directory, "azt1d/CGM Records/Subject $n").run { mkdirs(); File(this, "Subject $n.csv").writeText(StudyFixtures.azt1d(600)) } }
        File(directory, "azt1d/CGM Records/Subject 3/Subject 3.csv").writeText("no,such,columns")
        return File(directory, "azt1d")
    }

    @Test
    fun `a corpus gives cohort reports and a normalized copy that gives the same ones`() {
        val out = File(directory, "reports")
        val copy = File(directory, "normalized")
        run("--corpus", corpus().path, "--replay", "--out", out.path, "--export-normalized", copy.path)
        assertThat(out.list()!!.toList()).containsExactly("cohort-baseline.md", "cohort-baseline.json", "cohort-replay.md", "cohort-replay.json")
        assertThat(File(out, "cohort-baseline.md").readText()).contains("2 subjects read of 3 in the corpus, 1 unreadable")
        assertThat(File(out, "cohort-replay.md").readText()).contains("NON-COUNTERFACTUAL")
        assertThat(copy.list()!!.toList()).containsExactly("1.ndjson.gz", "2.ndjson.gz")

        val again = File(directory, "again")
        run("--corpus", copy.path, "--format", "normalized", "--replay", "--out", again.path)
        fun table(folder: File, name: String) = File(folder, name).readText().substringAfter("## Subjects").lines().filter { it.startsWith("| 1 |") || it.startsWith("| 2 |") }
        for (name in listOf("cohort-baseline.md", "cohort-replay.md")) assertThat(table(again, name)).isEqualTo(table(out, name).also { assertThat(it).hasSize(2) })
    }

    @Test
    fun `one subject gives the detailed reports, and a limit takes the first`() {
        val corpus = corpus().path
        assertThat(run("--corpus", corpus, "--format", "azt1d", "--subject", "2")).contains("# Baseline: AZT1D subject 2")
        assertThat(run("--corpus", corpus, "--max-subjects", "2")).contains("2 subjects read of 3 in the corpus, 0 unreadable")
        assertThat(assertThrows<IllegalArgumentException> { run("--corpus", corpus, "--subject", "4") }).hasMessageThat().contains("such as 1, 2, 3")
        assertThrows<IllegalArgumentException> { run("--corpus", corpus, "--max-subjects", "0") }
        assertThrows<IllegalArgumentException> { run("--corpus", corpus, "--format", "tidepool") }
        assertThrows<IllegalArgumentException> { run("--nightscout", corpus, "--format", "azt1d") }
    }

    @Test
    fun `no copy may be written into a git checkout or worktree`() {
        val corpus = corpus().path
        val inside = File(SimTestPaths.resolveResDir(), "never-created")
        val worktree = File(directory, "worktree").apply { mkdirs() }
        File(worktree, ".git").writeText("gitdir: /elsewhere")
        for (target in listOf(inside, File(worktree, "a/b"))) {
            val error = assertThrows<IllegalArgumentException> { run("--corpus", corpus, "--export-normalized", target.path) }
            assertThat(error).hasMessageThat().contains("--export-normalized is inside the git checkout")
            assertThat(target.exists()).isFalse()
        }
    }

    @Test
    fun `mistyped arguments are refused`() {
        assertThrows<IllegalArgumentException> { run("--nightscuot", "x") }
        assertThrows<IllegalArgumentException> { run("--zone", "UTC") }
        assertThrows<IllegalArgumentException> { run("--nightscout", nightscoutExport().path, "--from", "yesterday") }
        assertThrows<IllegalArgumentException> { run("--nightscout", nightscoutExport().path, "--replay", "--max-iob", "NaN") }
        assertThrows<IllegalArgumentException> { run("--nightscout", nightscoutExport().path, "--replay", "--max-iob", "-1") }
        assertThrows<IllegalArgumentException> { run("--nightscout", nightscoutExport().path, "--replay", "--max-basal", "0") }
    }
}
