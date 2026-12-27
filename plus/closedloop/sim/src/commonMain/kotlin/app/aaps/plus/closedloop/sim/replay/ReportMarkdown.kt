package app.aaps.plus.closedloop.sim.replay

import app.aaps.plus.closedloop.sim.artifact.RunArtifact.Companion.fmt1
import app.aaps.plus.closedloop.sim.artifact.RunArtifact.Companion.fmt2
import app.aaps.plus.closedloop.sim.data.DataAuditReport
import app.aaps.plus.closedloop.sim.data.DataGap
import app.aaps.plus.closedloop.sim.metrics.TraceMetrics
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

object ReportMarkdown {

    private const val MAX_GAPS_PER_KIND = 10

    fun baseline(report: BaselineReport): String = buildString {
        val audit = report.audit
        val window = report.window
        appendLine("# Baseline: ${report.datasetLabel}")
        appendLine()
        appendLine("${time(audit.windowStartMs, audit)} to ${time(audit.windowEndMs, audit)} (${audit.zoneId}), ${fmt1(window.cgm.windowDays)} days, CGM active ${fmt1(window.cgm.activePct)}%.")
        appendLine("ATTD sufficiency (14 days at 70% active): **${if (window.cgm.attdSufficient) "met" else "NOT met"}**.")
        appendLine()
        appendLine("| | Periods | Days | Active % | Sufficient | $METRIC_HEADER | Insulin U/day | Carbs g/day |")
        appendLine("|---|---|---|---|---|$METRIC_RULE|---|---|")
        val days = (window.endMs - window.startMs) / 86_400_000.0
        appendLine(
            "| All | ${report.periods.size} | ${fmt1(days)} | ${fmt1(window.cgm.activePct)} | ${yesNo(window.cgm.attdSufficient)} | ${metrics(window.metrics)} | " +
                "${perDay(window.insulin.totalUnits, days)} | ${perDay(window.carbGrams, days)} |"
        )
        listOf("Announced carbs" to report.announcedCarbs, "Zero carbs entered" to report.zeroCarbs).forEach { (name, g) ->
            appendLine(
                "| $name | ${g.periods} | ${fmt1(g.days)} | ${fmt1(g.activePct)} | ${yesNo(g.attdSufficient)} | ${metrics(g.metrics)} | " +
                    "${perDay(g.insulin.totalUnits, g.days)} | ${perDay(g.carbGrams, g.days)} |"
            )
        }
        appendLine()
        appendLine("Insulin over the window: basal ${fmt1(window.insulin.basalUnits)} U, bolus ${fmt1(window.insulin.bolusUnits)} U, SMB ${fmt1(window.insulin.smbUnits)} U, extended ${fmt1(window.insulin.extendedUnits)} U.")
        if (window.insulin.basalUnknownMinutes > 0) appendLine("Basal is unknown for ${window.insulin.basalUnknownMinutes} min and counted as 0.")
        appendLine("A period without carbs may hold meals that were not entered.")
        appendLine()
        appendLine("## Periods")
        appendLine()
        appendLine("| Period | Active % | $METRIC_HEADER | Basal U | Bolus U | SMB U | Extended U | Carbs g (entries) |")
        appendLine("|---|---|$METRIC_RULE|---|---|---|---|---|")
        report.periods.forEach { p ->
            appendLine(
                "| ${p.label} | ${fmt1(p.cgm.activePct)} | ${metrics(p.metrics)} | ${fmt1(p.insulin.basalUnits)} | ${fmt1(p.insulin.bolusUnits)} | " +
                    "${fmt1(p.insulin.smbUnits)} | ${fmt1(p.insulin.extendedUnits)} | ${fmt1(p.carbGrams)} (${p.carbEntries}) |"
            )
        }
        appendLine()
        append(auditSection(audit))
    }

    fun replay(artifact: ReplayArtifact): String = buildString {
        val horizon = artifact.divergenceHorizon
        appendLine("# Replay: ${artifact.datasetLabel} with ${artifact.controllerId}")
        appendLine()
        appendLine("> **${artifact.banner}**")
        appendLine()
        appendLine("| | |")
        appendLine("|---|---|")
        appendLine("| Cycles replayed | ${horizon.totalCycles} (${artifact.comparedWithDecisions} against recorded decisions, ${artifact.comparedWithTreatments} against treatments) |")
        appendLine("| Skipped | ${if (artifact.skippedCycles.isEmpty()) "0" else artifact.skippedCycles.entries.joinToString { "${it.value} ${it.key}" }} |")
        appendLine("| Agreement within tolerance | ${artifact.agreementPct?.let { fmt2(it) + "%" } ?: "-"} |")
        appendLine("| Tolerances | ${artifact.tolerances.rateUph} U/h, ${artifact.tolerances.durationMinutes} min, ${artifact.tolerances.smbUnits} U |")
        appendLine("| Rejected controller outputs | ${artifact.rejectedOutputs} |")
        appendLine("| Dynamic ISF | ${artifact.controller.dynIsfMode} |")
        if (horizon.hasDiverged) {
            appendLine("| Divergence horizon | cycle ${horizon.firstDivergentCycleIndex} at ${time(horizon.firstDivergentTimeMs!!, artifact.audit)}, on ${horizon.field} |")
            appendLine("| Recorded | ${horizon.expected} |")
            appendLine("| Replayed | ${horizon.actual} |")
            artifact.firstDifference?.let { appendLine("| Difference | ${it.rateUph} U/h, ${it.durationMinutes ?: "-"} min, ${it.smbUnits} U |") }
        }
        appendLine()
        appendLine("Assumed, because the history does not say:")
        appendLine()
        artifact.assumptions.forEach { appendLine("- $it") }
        appendLine()
    }

    fun auditSection(audit: DataAuditReport): String = buildString {
        val c = audit.counts
        appendLine("## Data audit")
        appendLine()
        appendLine(
            "${c.glucose} readings, ${c.boluses} boluses, ${c.smbs} SMBs, ${c.carbs} carb entries, ${c.tempBasals} temporary basals, ${c.extendedBoluses} extended boluses, " +
                "${c.effectiveProfiles} effective profiles, ${c.profileSwitches} profile switches, ${c.tempTargets} temporary targets, ${c.therapyEvents} events, ${c.decisions} recorded decisions."
        )
        appendLine("CGM gaps: ${audit.cgm.gapsOver7Min} over 7 min, ${audit.cgm.gapsOver15Min} over 15 min, longest ${fmt1(audit.cgm.longestGapMinutes)} min.")
        appendLine()
        appendLine("| Gap | Count | From | To | Detail |")
        appendLine("|---|---|---|---|---|")
        audit.gaps.groupBy { it.kind }.forEach { (kind, gaps) ->
            val longestFirst = gaps.sortedByDescending { (it.endMs ?: 0L) - (it.startMs ?: 0L) }
            longestFirst.take(MAX_GAPS_PER_KIND).forEach { appendLine(row(it, audit)) }
            if (gaps.size > MAX_GAPS_PER_KIND) appendLine("| $kind | ${gaps.drop(MAX_GAPS_PER_KIND).size} more | | | listed in the JSON report |")
        }
    }

    private const val METRIC_HEADER = "TIR 70-180 | <70 | <54 | >180 | >250 | Mean mg/dL | CV | GMI"
    private const val METRIC_RULE = "---|---|---|---|---|---|---|---"

    private fun metrics(m: TraceMetrics?): String = if (m == null) List(8) { "-" }.joinToString(" | ") else
        listOf(m.tirPct, m.tbr70Pct, m.tbr54Pct, m.tar180Pct, m.tar250Pct, m.meanMgdl, m.cvPct, m.gmiPct).joinToString(" | ") { fmt1(it) }

    private fun row(gap: DataGap, audit: DataAuditReport): String =
        "| ${gap.kind} | ${gap.count} | ${gap.startMs?.let { time(it, audit) }.orEmpty()} | ${gap.endMs?.let { time(it, audit) }.orEmpty()} | ${tableCell(gap.detail)} |"

    private fun time(ms: Long, audit: DataAuditReport): String =
        Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.of(audit.zoneId)).toString().take(16).replace('T', ' ')

    private fun perDay(units: Double, days: Double): String = if (days > 0.0) fmt1(units / days) else "-"
    private fun yesNo(value: Boolean): String = if (value) "yes" else "no"
}
