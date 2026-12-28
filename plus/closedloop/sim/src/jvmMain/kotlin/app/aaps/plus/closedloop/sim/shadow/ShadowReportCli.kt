package app.aaps.plus.closedloop.sim.shadow

import app.aaps.plus.closedloop.sim.outsideGitCheckout
import java.io.File
import kotlin.system.exitProcess

/** Divergence report for the shadow logs of one person. */
object ShadowReportCli {

    private val VALUE_OPTIONS = setOf("input", "out", "top")

    val USAGE = """
        Usage: ShadowReportCli --input <file or dir> [options]
          --input <file or dir>  a shadow log (${ShadowCycleRecord.SCHEMA}), or a directory with .ndjson and .ndjson.gz ones
          --out <file>           write the Markdown report there; default prints it
          --top <n>              how many of the largest divergences to list (default: ${ShadowDivergenceAnalyzer.DEFAULT_TOP})
    """.trimIndent()

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            run(args.toList(), System.out)
        } catch (e: Exception) {
            System.err.println(e.message ?: e.toString())
            exitProcess(1)
        }
    }

    fun run(args: List<String>, out: Appendable) {
        if (args.isEmpty() || "--help" in args) {
            out.appendLine(USAGE)
            return
        }
        val options = parse(args)
        val input = File(requireNotNull(options["input"]) { "--input is missing\n$USAGE" })
        val top = options["top"]?.let { requireNotNull(it.toIntOrNull()?.takeIf { n -> n > 0 }) { "--top needs a positive whole number, not '$it'" } }
        val target = options["out"]?.let { outsideGitCheckout("out", it) }
        require(target?.isDirectory != true) { "--out is a directory; name a file" }

        val markdown = ShadowLogArchive(input).use { archive ->
            require(archive.files.none { it.canonicalFile == target }) { "--out is one of the logs to read" }
            val analyzer = ShadowDivergenceAnalyzer(top ?: ShadowDivergenceAnalyzer.DEFAULT_TOP)
            archive.records().forEach(analyzer::add)
            ShadowReportMarkdown.render(analyzer.report(archive.ingest()))
        }
        if (target == null) {
            out.append(markdown)
            return
        }
        target.parentFile.let { check(it.isDirectory || it.mkdirs()) { "Cannot create $it" } }
        target.writeText(markdown)
        out.appendLine("Wrote $target")
    }

    private fun parse(args: List<String>): Map<String, String> {
        val options = linkedMapOf<String, String>()
        for (pair in args.chunked(2)) {
            val name = pair[0].removePrefix("--")
            require(pair[0].startsWith("--") && name in VALUE_OPTIONS) { "Unknown argument '${pair[0]}'\n$USAGE" }
            require(name !in options) { "--$name is given twice" }
            options[name] = requireNotNull(pair.getOrNull(1)) { "--$name needs a value" }
        }
        return options
    }
}
