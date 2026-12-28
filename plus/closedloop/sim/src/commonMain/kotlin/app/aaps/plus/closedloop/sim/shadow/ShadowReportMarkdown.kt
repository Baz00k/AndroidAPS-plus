package app.aaps.plus.closedloop.sim.shadow

import app.aaps.plus.closedloop.sim.artifact.RunArtifact.Companion.fmt1
import app.aaps.plus.closedloop.sim.artifact.RunArtifact.Companion.fmt2
import app.aaps.plus.closedloop.sim.replay.tableCell
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.math.round
import kotlin.time.Instant

object ShadowReportMarkdown {

    const val BANNER = "NON-COUNTERFACTUAL: every cycle is one comparison on the glucose and insulin that the live algorithm's dosing led to. " +
        "The shadow's insulin was never given, so its deltas do not add up to insulin it would have delivered, and nothing here is a glucose outcome."

    private val BLANK_LINES = Regex("\n{3,}")

    fun render(report: ShadowDivergenceReport): String = buildString {
        appendLine("# Shadow divergence")
        appendLine()
        appendLine("> **$BANNER**")
        appendLine()
        if (report.firstTimestampMs != null && report.lastTimestampMs != null) {
            appendLine("${time(report.firstTimestampMs)} to ${time(report.lastTimestampMs)} (UTC), ${fmt1(report.spanDays)} days. Deltas are shadow minus live.")
        } else {
            appendLine("**The input holds no readable cycle.**")
        }
        appendLine()
        health(report)
        basal(report.basal)
        smb(report.smb)
        suspends(report.suspends)
        counts("Set failure", "State", report.setFailureStates, report.totalCycles)
        counts("Supervisor violations", "Violation", report.supervisorViolations, report.totalCycles)
        divergences(report.largestDivergences)
        ingest(report.ingest)
    }.replace(BLANK_LINES, "\n\n").trimEnd() + "\n"

    private fun StringBuilder.health(report: ShadowDivergenceReport) = with(report) {
        table(
            "Cycles", "Count",
            "Total" to "$totalCycles",
            "Valid shadow cycles" to share(validShadowCycles, totalCycles),
            "Shadow timeouts" to share(timeouts, totalCycles),
            "Shadow errors" to share(errors, totalCycles),
            "Shadow invalid for another reason" to share(otherInvalidCycles, totalCycles),
            "Compared, both decisions usable" to share(comparedCycles, totalCycles)
        )
        appendLine("A cycle can count as both a timeout and an error.")
        section("Latency")
        appendLine("| | Samples | p50 ms | p95 ms | Max ms |")
        appendLine("|---|---|---|---|---|")
        listOf("Solver" to solverLatency, "Wall clock" to wallClock).forEach { (name, l) ->
            appendLine("| $name | ${l.samples} | ${number(l.p50Ms, ::fmt1)} | ${number(l.p95Ms, ::fmt1)} | ${number(l.maxMs, ::fmt1)} |")
        }
        appendLine()
        appendLine("Over all cycles that logged one, timeouts included. Percentiles are within ${PercentileSketch.RELATIVE_ERROR * 100}% of the exact ones.")
    }

    private fun StringBuilder.basal(b: BasalComparison) {
        section("Basal")
        table(
            "Basal in force", "",
            "Cycles compared" to "${b.cycles}",
            "Agreement within ${fmt2(ShadowDivergenceAnalyzer.RATE_TOLERANCE_UPH)} U/h" to share(b.agreeing, b.cycles),
            "Mean absolute delta" to number(b.meanAbsDeltaUph, ::fmt3) + " U/h",
            "p95 absolute delta" to number(b.p95AbsDeltaUph, ::fmt3) + " U/h",
            "Mean delta" to number(b.meanDeltaUph, ::signed) + " U/h",
            "Reconstructed" to share(b.reconstructedCycles, b.cycles),
            "Left out, scheduled basal unknown" to "${b.unknownCycles}"
        )
        appendLine(
            "Reconstructed: at least one side left the running basal alone. It is taken to be the last logged live temporary basal until that ends, " +
                "then the scheduled basal, which assumes that live commands were enacted."
        )
    }

    private fun StringBuilder.smb(s: SmbComparison) {
        section("SMB")
        table(
            "SMB", "Cycles",
            "Neither" to share(s.bothZero, s.cycles),
            "Both" to share(s.bothPositive, s.cycles),
            "Shadow only" to share(s.shadowOnly, s.cycles),
            "Live only" to share(s.liveOnly, s.cycles)
        )
        appendLine("Mean delta ${number(s.meanDeltaUnits, ::signed)} U per cycle, total ${signed(s.totalDeltaUnits)} U.")
    }

    private fun StringBuilder.suspends(s: SuspendComparison) {
        section("Suspends")
        table(
            "Suspended at 0 U/h without an SMB", "Cycles",
            "Shadow suspended, live dosed above basal" to share(s.shadowSuspendedLiveAbove, s.cycles),
            "Live suspended, shadow dosed above basal" to share(s.liveSuspendedShadowAbove, s.cycles),
            "Both suspended" to share(s.bothSuspended, s.cycles),
            "Shadow suspended" to share(s.shadowSuspended, s.cycles),
            "Live suspended" to share(s.liveSuspended, s.cycles)
        )
        appendLine("Of the ${s.cycles} compared cycles that logged the scheduled basal. Above basal means an SMB or a basal over the scheduled one.")
    }

    private fun StringBuilder.counts(title: String, name: String, counts: Map<String, Long>, total: Long) {
        section(title)
        if (counts.isEmpty()) appendLine("None logged.")
        else table(name, "Cycles", *counts.map { (key, count) -> tableCell(key) to share(count, total) }.toTypedArray())
    }

    private fun StringBuilder.divergences(largest: List<DosingDivergence>) {
        section("Largest divergences")
        if (largest.isEmpty()) {
            appendLine("None.")
            return
        }
        appendLine("By the insulin of the next ${ShadowDivergenceAnalyzer.HORIZON_MINUTES} min, SMB included. Neighbouring cycles often share one cause.")
        appendLine()
        appendLine("| # | Time (UTC) | Glucose mg/dL | IOB U | COB g | Live | Shadow | Net U |")
        appendLine("|---|---|---|---|---|---|---|---|")
        largest.forEachIndexed { i, d ->
            val r = d.record
            appendLine(
                "| ${i + 1} | ${time(r.timestampMs)} | ${number(r.glucoseMgdl, ::fmt1)} | ${number(r.iobUnits, ::fmt2)} | ${number(r.cobGrams, ::fmt1)} | " +
                    "${command(r.live, d.liveRateUph)} | ${command(r.shadow, d.shadowRateUph)} | ${signed(d.netUnits)} |"
            )
        }
        appendLine()
        appendLine("| # | Live reason | Shadow reason |")
        appendLine("|---|---|---|")
        largest.forEachIndexed { i, d -> appendLine("| ${i + 1} | ${reason(d.record.live)} | ${reason(d.record.shadow)} |") }
    }

    private fun StringBuilder.ingest(ingest: ShadowIngest) {
        section("Input")
        table(
            "Left out of the analysis", "Count",
            "Malformed lines" to "${ingest.malformedLines}",
            "Duplicate timestamps" to "${ingest.duplicates} (${ingest.conflictingDuplicates} with other content than the record kept)",
            "Records too far out of order" to "${ingest.lateRecords}",
            "Files not readable to their end" to "${ingest.damagedFiles.size} of ${ingest.files}"
        )
        if (ingest.malformedExamples.isNotEmpty()) appendLine("Malformed lines, the first ${ingest.malformedExamples.size}:\n")
        ingest.malformedExamples.forEach { appendLine("- ${tableCell(it)}") }
        if (ingest.damagedFiles.isNotEmpty()) appendLine("\nFiles not readable to their end:\n")
        ingest.damagedFiles.forEach { appendLine("- ${tableCell(it)}") }
    }

    private fun StringBuilder.section(title: String) {
        appendLine()
        appendLine("## $title")
        appendLine()
    }

    private fun StringBuilder.table(left: String, right: String, vararg rows: Pair<String, String>) {
        appendLine("| $left | $right |")
        appendLine("|---|---|")
        rows.forEach { (name, value) -> appendLine("| $name | $value |") }
        appendLine()
    }

    private fun command(decision: ShadowDecisionSnapshot, rateInForce: Double): String {
        val basal = when {
            decision.rateUph == null -> "no change (${fmt2(rateInForce)} U/h)"
            decision.durationMinutes == 0 -> "cancel (${fmt2(rateInForce)} U/h)"
            else -> "${fmt2(decision.rateUph)} U/h for ${decision.durationMinutes} min"
        }
        return "$basal, SMB ${fmt2(decision.bolusUnits ?: 0.0)} U"
    }

    private fun reason(decision: ShadowDecisionSnapshot): String =
        tableCell(listOf(decision.limitingFactor, decision.reason).filter { it.isNotBlank() }.joinToString(": ")).ifEmpty { "-" }

    private fun share(count: Long, of: Long): String = if (of == 0L) "$count" else "$count (${fmt1(100.0 * count / of)}%)"
    private fun number(value: Double?, format: (Double) -> String): String = value?.let(format) ?: "-"
    private fun signed(value: Double): String = fmt3(value).let { if (it.startsWith("-") || it == "0.000") it else "+$it" }
    private fun fmt3(value: Double): String {
        val scaled = round(value * 1000.0).toLong()
        val digits = abs(scaled).toString().padStart(4, '0')
        return (if (scaled < 0) "-" else "") + digits.dropLast(3) + "." + digits.takeLast(3)
    }

    private fun time(ms: Long): String = Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.UTC).toString().take(16).replace('T', ' ')
}
