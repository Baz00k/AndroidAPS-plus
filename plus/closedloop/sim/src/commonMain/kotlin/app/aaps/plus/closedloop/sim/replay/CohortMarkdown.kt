package app.aaps.plus.closedloop.sim.replay

import app.aaps.plus.closedloop.sim.artifact.RunArtifact.Companion.fmt1
import app.aaps.plus.closedloop.sim.artifact.RunArtifact.Companion.fmt2

object CohortMarkdown {

    private const val MAX_ROWS = 50

    fun baseline(report: CohortBaseline): String = buildString {
        appendLine("# Cohort baseline: ${report.corpus}")
        appendLine()
        appendLine("${report.subjectsRead} subjects read of ${report.subjectsInCorpus} in the corpus, ${report.unreadable.size} unreadable.")
        appendLine("ATTD sufficiency (14 days at 70% active): **${report.attdSufficient} of ${report.subjectsRead} subjects**.")
        appendLine()
        appendLine("Median [quartiles] (range) over subjects. Every subject weighs the same.")
        appendLine()
        val groups = listOf("All" to report.all, "Sufficient only" to report.sufficientOnly, "Announced carbs" to report.announcedCarbs, "Zero carbs entered" to report.zeroCarbs)
        appendLine("| | ${groups.joinToString(" | ") { (name, group) -> "$name (${group.subjects})" }} |")
        appendLine("|---|${"---|".repeat(groups.size)}")
        listOf<Pair<String, (CohortMetrics) -> Distribution?>>(
            "TIR 70-180 %" to { it.tirPct }, "<70 %" to { it.tbr70Pct }, "<54 %" to { it.tbr54Pct }, ">180 %" to { it.tar180Pct }, ">250 %" to { it.tar250Pct },
            "Mean mg/dL" to { it.meanMgdl }, "CV %" to { it.cvPct }, "GMI %" to { it.gmiPct }
        ).forEach { (name, value) -> appendLine("| $name | ${groups.joinToString(" | ") { spread(value(it.second)) }} |") }
        appendLine()
        appendLine("CGM active: ${spread(report.activePct)}%. Days on record: ${spread(report.days)}.")
        appendLine("A period without carbs may hold meals that were not entered.")
        appendLine()
        appendLine("## Data gaps")
        appendLine()
        appendLine("Counts are records, minutes or spans, depending on the kind.")
        appendLine()
        appendLine("| Gap | Subjects | Count |")
        appendLine("|---|---|---|")
        report.gaps.forEach { appendLine("| ${it.kind} | ${it.subjects} | ${it.count} |") }
        if (report.unreadable.isNotEmpty()) {
            appendLine()
            appendLine("## Unreadable subjects")
            appendLine()
            appendLine("| Subject | Reason |")
            appendLine("|---|---|")
            rows(report.unreadable) { "| ${cell(it.subjectId)} | ${cell(it.reason)} |" }
        }
        appendLine()
        appendLine("## Subjects")
        appendLine()
        appendLine("| Subject | Days | Active % | Sufficient | TIR | <70 | >180 | CV | Insulin U/day | Carbs g/day |")
        appendLine("|---|---|---|---|---|---|---|---|---|---|")
        rows(report.subjects) { s ->
            val m = s.all
            "| ${cell(s.subjectId)} | ${fmt1(s.days)} | ${fmt1(s.activePct)} | ${if (s.attdSufficient) "yes" else "no"} | ${number(m?.tirPct)} | ${number(m?.tbr70Pct)} | " +
                "${number(m?.tar180Pct)} | ${number(m?.cvPct)} | ${number(s.insulinUnitsPerDay)} | ${fmt1(s.carbGramsPerDay)} |"
        }
    }

    fun replay(report: CohortReplay): String = buildString {
        appendLine("# Cohort replay: ${report.corpus} with ${report.controllerId}")
        appendLine()
        appendLine("> **${report.banner}**")
        appendLine()
        appendLine("| | |")
        appendLine("|---|---|")
        appendLine("| Subjects replayed | ${report.subjectsReplayed} (${report.subjectsWithoutCycles} had no cycle to replay) |")
        appendLine("| Cycles | ${report.cycles} |")
        appendLine("| Subjects whose controller threw | ${report.subjectsWithControllerErrors} |")
        appendLine("| Rejected controller outputs | ${report.rejectedOutputs} in ${report.subjectsWithRejectedOutputs} subjects |")
        appendLine("| Agreement per subject | ${spread(report.agreementPct)}% |")
        appendLine("| First divergent cycle per subject | ${spread(report.firstDivergentCycle)} |")
        appendLine("| Subjects that never diverged | ${report.subjectsNeverDiverged} |")
        appendLine("| Tolerances | ${report.tolerances.rateUph} U/h, ${report.tolerances.durationMinutes} min, ${report.tolerances.smbUnits} U |")
        appendLine("| Dynamic ISF | ${report.controller.dynIsfMode} |")
        appendLine()
        appendLine("| Diverged on, or fault | Cycles |")
        appendLine("|---|---|")
        report.divergentFields.entries.sortedByDescending { it.value }.forEach { appendLine("| ${it.key} | ${it.value} |") }
        appendLine()
        appendLine("| Skipped because of | Cycles |")
        appendLine("|---|---|")
        report.skippedCycles.entries.sortedByDescending { it.value }.forEach { appendLine("| ${it.key} | ${it.value} |") }
        appendLine()
        appendLine("## Subjects")
        appendLine()
        appendLine("| Subject | Cycles | Against decisions | Agreement | First divergent cycle | Rejected | Controller error |")
        appendLine("|---|---|---|---|---|---|---|")
        rows(report.subjects) { s ->
            "| ${cell(s.subjectId)} | ${s.cycles} | ${s.comparedWithDecisions} | ${s.agreementPct?.let { fmt2(it) + "%" } ?: "-"} | ${s.firstDivergentCycle ?: "-"} | " +
                "${s.rejectedOutputs} | ${s.error?.let(::cell) ?: "-"} |"
        }
    }

    private fun <T> StringBuilder.rows(items: List<T>, row: (T) -> String) {
        items.take(MAX_ROWS).forEach { appendLine(row(it)) }
        if (items.size > MAX_ROWS) {
            appendLine()
            appendLine("${items.size - MAX_ROWS} more are in the JSON report.")
        }
    }

    private fun spread(d: Distribution?): String = if (d == null) "-" else "${fmt1(d.median)} [${fmt1(d.q1)}-${fmt1(d.q3)}] (${fmt1(d.min)}-${fmt1(d.max)})"
    private fun number(v: Double?): String = v?.let(::fmt1) ?: "-"
    private fun cell(text: String): String = tableCell(text)
}

private val LINE_BREAK = Regex("[\\r\\n]+")

internal fun tableCell(text: String): String = text.replace(LINE_BREAK, " ").replace("|", "\\|")
