package app.aaps.plus.closedloop.sim.replay

import app.aaps.core.data.model.ICfg
import app.aaps.plus.closedloop.sim.data.CorpusFormat
import app.aaps.plus.closedloop.sim.data.CorpusOptions
import app.aaps.plus.closedloop.sim.data.DatasetCorpus
import app.aaps.plus.closedloop.sim.data.HistoricalDataset
import app.aaps.plus.closedloop.sim.data.LocalCorpora
import app.aaps.plus.closedloop.sim.data.ProfileJson
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import java.io.File
import kotlin.system.exitProcess

/** Baseline and replay reports for one person's history or a corpus of many. See docs/closed-loop/replay.md. */
object ReplayCli {

    /** Lives in the test source set, because the harness itself must not depend on `:plugins:aps`. */
    private const val OREF1 = "app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter"

    private val VALUE_OPTIONS = setOf(
        "nightscout", "aaps-db", "corpus", "format", "subject", "max-subjects", "export-normalized", "zone", "from", "to", "period", "out", "controller", "max-basal", "max-iob",
        "tdd", "entry-units", "insulin-peak", "insulin-dia"
    )
    private val FLAGS = setOf("replay", "dyn-isf", "smb-always", "help")

    val USAGE = """
        Usage: ReplayCli (--nightscout <dir> | --aaps-db <file or dir> | --corpus <dir> [--format <format>]) [options]
          --format <format>      auto (default), ${CorpusFormat.entries.joinToString { it.option }}
          --subject <id>         only this one, with the detailed reports of a single history
          --max-subjects <n>     only the first n
          --export-normalized <dir>
                                 also write every history read there, as aapsplus-history-v1
          --zone <id>            time zone of histories that name none (default: this machine's for one history, else UTC)
          --from, --to <time>    ISO time with or without offset; default is the whole history
          --period day|week      how to split the baseline (default: day)
          --out <dir>            write baseline and replay reports there, as Markdown and JSON; default prints Markdown
          --replay               also replay a controller over the history
          --controller <class>   controller to replay (default: oref1)
          --dyn-isf              replay with dynamic ISF
          --smb-always           allow SMB always, where the history does not hold the setting
          --max-basal <U/h>, --max-iob <U>, --tdd <U>
                                 used where the history does not hold them
          --entry-units mmol|mg/dl
                                 unit of Nightscout entries that name none
          --insulin-peak <min>, --insulin-dia <h>
                                 insulin of Nightscout records that name none (default: 75 min, 5 h)
    """.trimIndent()

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            run(args.toList(), System.out, System.err)
        } catch (e: Exception) {
            System.err.println(e.message ?: e.toString())
            exitProcess(1)
        }
    }

    fun run(args: List<String>, out: Appendable, progress: Appendable = StringBuilder()) {
        val options = parse(args)
        if (args.isEmpty() || "help" in options) {
            out.appendLine(USAGE)
            return
        }
        val weekly = when (val period = options["period"] ?: "day") {
            "day" -> false
            "week" -> true
            else -> throw IllegalArgumentException("--period is day or week, not '$period'")
        }
        val config = replayConfig(options)
        val newController = { controller(options["controller"] ?: OREF1) }
        if ("replay" in options) newController()
        val target = options["out"]?.let { outputDirectory("out", it) }
        val exports = options["export-normalized"]?.let { outputDirectory("export-normalized", it) }
        val corpus = open(options)
        val subjects = subjects(corpus, options)
        fun export(id: String, dataset: HistoricalDataset) {
            if (exports != null) LocalCorpora.export(dataset, id, exports)
        }

        if (subjects.size == 1) {
            val dataset = corpus.load(subjects.single())
            export(subjects.single(), dataset)
            val baseline = if (weekly) HistoricalBaselineAnalyzer.analyzeByWeek(dataset) else HistoricalBaselineAnalyzer.analyzeByDay(dataset)
            emit(target, out, "baseline", ReportMarkdown.baseline(baseline), baseline::toJson)
            if ("replay" in options) {
                val artifact = HistoricalReplayer(config).replay(dataset, newController())
                emit(target, out, "replay", ReportMarkdown.replay(artifact), artifact::toJson)
            }
            return
        }
        var done = 0
        val runner = CohortReplayRunner(weekly, if ("replay" in options) CohortController(config, newController) else null)
        val result = runner.run(corpus, subjects) { id, dataset ->
            progress.appendLine("${++done}/${subjects.size} $id")
            export(id, dataset)
        }
        emit(target, out, "cohort-baseline", CohortMarkdown.baseline(result.baseline), result.baseline::toJson)
        result.replay?.let { emit(target, out, "cohort-replay", CohortMarkdown.replay(it), it::toJson) }
    }

    private fun parse(args: List<String>): Map<String, String> {
        val options = linkedMapOf<String, String>()
        var i = 0
        while (i < args.size) {
            val name = args[i].removePrefix("--")
            require(args[i].startsWith("--") && (name in VALUE_OPTIONS || name in FLAGS)) { "Unknown argument '${args[i]}'\n$USAGE" }
            options[name] = if (name in FLAGS) "" else requireNotNull(args.getOrNull(++i)) { "--$name needs a value" }
            i++
        }
        return options
    }

    /** What is written is as personal as its history, so it may not land where the next `git add` would pick it up. */
    private fun outputDirectory(option: String, path: String): File {
        val directory = File(path).canonicalFile
        val repository = generateSequence(directory) { it.parentFile }.firstOrNull { File(it, ".git").exists() }
        require(repository == null) { "--$option is inside the git checkout $repository; choose a directory outside it" }
        return directory.also { check(it.isDirectory || it.mkdirs()) { "Cannot create $it" } }
    }

    private fun open(options: Map<String, String>): DatasetCorpus {
        val source = listOf("nightscout", "aaps-db", "corpus").filter { it in options }.let {
            require(it.size == 1) { "Name exactly one of --nightscout, --aaps-db and --corpus" }
            it.single()
        }
        require(source == "corpus" || "format" !in options) { "--format goes with --corpus" }
        val format = when (val name = if (source == "corpus") options["format"] ?: "auto" else source) {
            "auto" -> null
            else -> requireNotNull(CorpusFormat.entries.firstOrNull { it.option == name }) { "--format is auto, ${CorpusFormat.entries.joinToString { it.option }}, not '$name'" }
        }
        return LocalCorpora.open(
            File(options.getValue(source)), format,
            CorpusOptions(
                zoneId = options["zone"], from = options["from"], to = options["to"],
                entryUnits = options["entry-units"]?.let { requireNotNull(ProfileJson.unitOrNull(it)) { "--entry-units is mmol or mg/dl, not '$it'" } },
                fallbackInsulin = ICfg("assumed rapid-acting", peak = number(options, "insulin-peak")?.toInt() ?: 75, dia = number(options, "insulin-dia") ?: 5.0, concentration = 1.0)
            )
        )
    }

    private fun subjects(corpus: DatasetCorpus, options: Map<String, String>): List<String> {
        options["subject"]?.let { id ->
            require("max-subjects" !in options) { "Name either --subject or --max-subjects" }
            require(id in corpus.subjectIds) { "No subject '$id'; the corpus has ${corpus.subjectIds.size}, such as ${corpus.subjectIds.take(5).joinToString()}" }
            return listOf(id)
        }
        val limit = options["max-subjects"]?.let { requireNotNull(it.toIntOrNull()?.takeIf { n -> n > 0 }) { "--max-subjects needs a positive whole number, not '$it'" } }
        return corpus.subjectIds.take(limit ?: Int.MAX_VALUE)
    }

    private fun replayConfig(options: Map<String, String>): ReplayConfig {
        val defaults = ReplayConfig()
        return defaults.copy(
            controller = ControllerConfig(
                dynIsfMode = "dyn-isf" in options,
                enableSmbAlways = "smb-always" in options,
                tdd = number(options, "tdd") ?: defaults.controller.tdd
            ),
            limits = defaults.limits.copy(
                maxBasalUph = number(options, "max-basal") ?: defaults.limits.maxBasalUph,
                maxIobUnits = number(options, "max-iob", allowZero = true) ?: defaults.limits.maxIobUnits
            )
        )
    }

    private fun number(options: Map<String, String>, name: String, allowZero: Boolean = false): Double? = options[name]?.let { text ->
        requireNotNull(text.toDoubleOrNull()?.takeIf { it.isFinite() && (it > 0.0 || allowZero && it == 0.0) }) {
            "--$name needs a ${if (allowZero) "number of at least 0" else "positive number"}, not '$text'"
        }
    }

    private fun controller(className: String): ControllerUnderTest = try {
        Class.forName(className).getDeclaredConstructor().newInstance() as ControllerUnderTest
    } catch (e: ReflectiveOperationException) {
        throw IllegalArgumentException("Cannot create controller $className. Run it through the Gradle task :plus:closedloop:sim:replayCli", e)
    }

    private fun emit(directory: File?, out: Appendable, name: String, markdown: String, json: () -> String) {
        if (directory == null) {
            out.appendLine(markdown)
            return
        }
        File(directory, "$name.md").writeText(markdown)
        File(directory, "$name.json").writeText(json())
        out.appendLine("Wrote $name.md and $name.json to $directory")
    }
}
