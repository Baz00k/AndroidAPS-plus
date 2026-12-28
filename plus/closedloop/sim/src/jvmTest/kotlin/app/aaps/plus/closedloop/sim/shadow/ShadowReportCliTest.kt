package app.aaps.plus.closedloop.sim.shadow

import app.aaps.plus.closedloop.sim.fakes.SimTestPaths
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ShadowReportCliTest {

    @TempDir
    lateinit var directory: File

    private fun run(vararg args: String) = StringBuilder().also { ShadowReportCli.run(args.toList(), it) }.toString()

    private fun logs(): File {
        val logs = File(directory, "logs").apply { mkdirs() }
        File(logs, "2.ndjson").writeText(ndjson(record(2, live(1.0, smb = 0.3, reason = "a|b\nc"), shadow(0.0, reason = "low").copy(limitingFactor = "HYPO_SUSPEND"), glucose = 71.0)) + "torn")
        File(logs, "1.ndjson").writeText(ndjson(record(0), record(1, shadow = shadow(1.5)).copy(iobUnits = 1.25, cobGrams = 20.0)))
        return logs
    }

    @Test
    fun `a directory of logs gives a report`() {
        val out = File(directory, "reports/shadow.md")
        assertThat(run("--input", logs().path, "--out", out.path)).contains("Wrote")
        val text = out.readText()
        assertThat(text).contains("NON-COUNTERFACTUAL")
        assertThat(text).contains("2024-06-15 00:00 to 2024-06-15 00:10 (UTC)")
        assertThat(text).contains("| Total | 3 |")
        assertThat(text).contains("| Malformed lines | 1 |")
        assertThat(text).contains("| Shadow suspended, live dosed above basal | 1 (33.3%) |")
        assertThat(text).contains("| 1 | 2024-06-15 00:10 | 71.0 | - | - | 1.00 U/h for 30 min, SMB 0.30 U | 0.00 U/h for 30 min, SMB 0.00 U | -0.800 |")
        assertThat(text).contains("| 2 | 2024-06-15 00:05 | 120.0 | 1.25 | 20.0 | 1.00 U/h for 30 min, SMB 0.00 U | 1.50 U/h for 30 min, SMB 0.00 U | +0.250 |")
        assertThat(text).contains("| 1 | a\\|b c | HYPO_SUSPEND: low |")
    }

    @Test
    fun `without a target the report is printed, and top limits its list`() {
        val text = run("--input", logs().path, "--top", "1")
        assertThat(text).startsWith("# Shadow divergence")
        assertThat(text).contains("-0.800 |")
        assertThat(text).doesNotContain("+0.250 |")
    }

    @Test
    fun `logs without a readable cycle give a report that says so`() {
        val log = File(directory, "empty.ndjson").apply { writeText("garbage\n") }
        val text = run("--input", log.path)
        assertThat(text).contains("The input holds no readable cycle.")
        assertThat(text).contains("| Malformed lines | 1 |")
        assertThat(text).doesNotContain("NaN")
    }

    @Test
    fun `no report may be written into a git checkout or worktree`() {
        val logs = logs().path
        val worktree = File(directory, "worktree").apply { mkdirs() }
        File(worktree, ".git").writeText("gitdir: /elsewhere")
        for (target in listOf(File(SimTestPaths.resolveResDir(), "never-created/shadow.md"), File(worktree, "a/shadow.md"), File(worktree, "shadow.md"))) {
            val error = assertThrows<IllegalArgumentException> { run("--input", logs, "--out", target.path) }
            assertThat(error).hasMessageThat().contains("--out is inside the git checkout")
            assertThat(target.exists()).isFalse()
        }
        assertThat(File(worktree, "a").exists()).isFalse()
    }

    @Test
    fun `a log is not overwritten by its report`() {
        val log = File(logs(), "1.ndjson")
        val before = log.readText()
        assertThrows<IllegalArgumentException> { run("--input", log.parent, "--out", log.path) }
        assertThrows<IllegalArgumentException> { run("--input", log.path, "--out", log.parent) }
        assertThat(log.readText()).isEqualTo(before)
    }

    @Test
    fun `mistyped arguments are refused`() {
        val logs = logs().path
        assertThat(run("--help")).contains("Usage")
        assertThrows<IllegalArgumentException> { run("--top", "5") }
        assertThrows<IllegalArgumentException> { run("--inptu", logs) }
        assertThrows<IllegalArgumentException> { run("--input") }
        assertThrows<IllegalArgumentException> { run("--input", logs, "--input", logs) }
        for (top in listOf("0", "-1", "many")) assertThrows<IllegalArgumentException> { run("--input", logs, "--top", top) }
    }
}
