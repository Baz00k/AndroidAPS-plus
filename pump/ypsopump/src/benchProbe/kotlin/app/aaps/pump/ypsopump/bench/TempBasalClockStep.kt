package app.aaps.pump.ypsopump.bench

import app.aaps.pump.ypsopump.protocol.HistoryRow
import app.aaps.pump.ypsopump.protocol.SystemStatus
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoCommands
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import app.aaps.pump.ypsopump.protocol.ble.GattLink
import app.aaps.pump.ypsopump.protocol.ble.MessageWrite
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalTime

/**
 * One lowering temporary basal, a time write while it runs and the phone's clock written back while it still runs,
 * with status and the pump's time read throughout. Both restores always run, the clock's first.
 */
object TempBasalClockStep {

    private val minutes = ArgumentSpec.Number("minutes", 15L..60L, false, "the temporary basal's duration: 15 to 60 minutes in steps of 15", 15, step = 15)
    private val watchSeconds = ArgumentSpec.Number("watchSeconds", 30L..600L, false, "seconds to watch after the time write, and again after the clock is set back", 130)

    private const val HOLD_MILLIS = 5_000L
    private const val HOLD_EVERY_MILLIS = 1_000L
    private const val WATCH_EVERY_MILLIS = 10_000L
    private const val NEWEST_ROWS = 8
    private const val RUN_MARGIN_SECONDS = 60L
    private const val TEMP_BASAL_ENDED = 10
    private const val DATE_SET = 12
    private const val TIME_SET = 13

    private const val BEFORE = "before the set"
    private const val AFTER_SET = "after the set"
    private const val AFTER_RESTORE = "after the restore"

    private class Sample(val sinceStart: Long, val status: SystemStatus?, val pumpTime: LocalTime?)

    private class Record(val run: TempBasalStep.Start) {

        val phases = linkedMapOf<String, MutableList<Sample>>()
        val links = mutableListOf<String>()
        var clockAnsweredAt: Long? = null
        var rows: List<HistoryRow>? = null
    }

    val step = BenchStep(
        name = "temp-basal-clock",
        answers = "Q-T, Q-R and Q-L: does a temporary basal keep its real duration when the pump's time is set over the link; does each set write one change row; does the link stay up",
        writesTo = setOf(YpsoCharacteristic.TEMP_BASAL_START_STOP, YpsoCharacteristic.SYSTEM_DATE, YpsoCharacteristic.SYSTEM_TIME, YpsoCharacteristic.EVENT_INDEX),
        counter = CounterNeed.REQUIRED,
        arguments = listOf(TempBasalStep.percent, minutes, BenchSteps.offsetMinutes, watchSeconds),
        sends = "TEMP_BASAL_START_STOP start of percent for minutes, once; SYSTEM_TIME hour, minute, second, no checksum: the phone's time + offsetMinutes; " +
            "then SYSTEM_DATE and SYSTEM_TIME, the phone's; then the stop; EVENT_INDEX GLB(0)",
        restores = "writes the phone's date and time and reads both back, then sends the stop while a temporary basal runs, each reconnecting first if needed; a failure is the first line",
        delivers = {
            "one temporary basal of ${number(TempBasalStep.percent)} % for ${number(minutes)} min, stopped after about ${HOLD_MILLIS / 1000 + 2 * number(watchSeconds)} s; it can only lower delivery"
        }
    ) {
        val wanted = args.number(TempBasalStep.percent).toInt()
        val duration = args.number(minutes).toInt()
        val watch = args.number(watchSeconds) * 1000
        val plaintext = when (val start = YpsoCommands.startTempBasal(wanted, duration)) {
            is YpsoEncoding.Ok      -> start.value
            is YpsoEncoding.Refused -> throw ProbeRefusal(start.reason)
        }
        val before = status("system status before the temporary basal") ?: throw ProbeRefusal("the system status did not read or decode, so nothing was sent")
        if (with(TempBasalStep) { before.tempBasalRuns() })
            throw ProbeRefusal("a temporary basal already runs (${before.tempBasalPercent} %, ${before.tempBasalMinutesRemaining} min left), so nothing was sent")
        val (now, pumpClock) = with(BenchSteps) { clockBefore("nothing was sent") }
        with(BenchSteps) { testTime(now) }
        val end = now.plusSeconds((HOLD_MILLIS + 2 * watch) / 1000 + RUN_MARGIN_SECONDS)
        if (end.toLocalDate() != now.toLocalDate() || end.toLocalTime() !in BenchSteps.CLOCK_WINDOW)
            throw ProbeRefusal("the phone's time ${now.toLocalTime()} comes within 15 minutes of midnight before this run would end, at about ${end.toLocalTime()} (fact K2); run this step later")
        checklist += "the pump's screen shows no running temporary basal"
        checklist += "the date and time on the pump's screen match the phone's"
        val record = Record(TempBasalStep.Start())
        val run = record.run
        try {
            val written = with(TempBasalStep) { start(run, restore(run), wanted, plaintext) }
            observe("temporary basal of $wanted % for $duration min: ${SessionText.write(written)}, answered ${run.answeredAt - run.startedAt} ms after the write began")
            if (!watch(record, BEFORE, HOLD_MILLIS, HOLD_EVERY_MILLIS, readTime = false)) return@BenchStep
            if (written != MessageWrite.Accepted) {
                observe("the start was not accepted, so the time was not written")
                return@BenchStep
            }
            if (record.phases[BEFORE]?.lastOrNull()?.status?.let { with(TempBasalStep) { it.tempBasalRuns() } } != true) {
                observe("the temporary basal does not show in the last status read, so the time was not written")
                return@BenchStep
            }
            val time = with(BenchSteps) { testTime(phone.now()) }
            val clock = BenchSteps.clockRestore(now, pumpClock, checksum = false)
            val clockWritten = change(clock, "time $time", first = true) {
                session.write(YpsoCharacteristic.SYSTEM_TIME, ProbeEncoders.time(time, false), "test time $time")
            }
            val clockAt = phone.elapsedMillis().also { record.clockAnsweredAt = it }
            observe("time $time write, no checksum, ${clockAt - run.answeredAt} ms after the start's answer: ${SessionText.write(clockWritten)}")
            if (watch(record, AFTER_SET, watch, WATCH_EVERY_MILLIS, readTime = true)) {
                restoreNow(clock)
                watch(record, AFTER_RESTORE, watch, WATCH_EVERY_MILLIS, readTime = true)
            }
            if (session.linkReady) {
                with(TempBasalStep) { stop(run, "stop of the temporary basal") }
                status("system status after the stop")
            }
            restoreAll()
            if (session.linkReady) record.rows = newestEvents(NEWEST_ROWS)
        } finally {
            restoreAll()
            summary(record, wanted, duration)
        }
    }

    /** Reads status, and the pump's time when [readTime], at once and then every [every] ms for [millis] ms; false when the link went down. */
    private suspend fun StepRun.watch(record: Record, phase: String, millis: Long, every: Long, readTime: Boolean): Boolean {
        val samples = record.phases.getOrPut(phase) { mutableListOf() }
        val from = phone.elapsedMillis()
        while (true) {
            if (!session.linkReady) return linkDown(record, phase, session.pump.link.value)
            val at = phone.elapsedMillis()
            val status = status("$phase, ${since(record, at)}: system status")
            val time = if (readTime && session.linkReady) time("pump time") else null
            samples += Sample(at - record.run.answeredAt, status, time)
            val left = from + millis - phone.elapsedMillis()
            if (left <= 0) return true
            val dropped = withTimeoutOrNull(minOf(every, left)) { session.pump.link.first { it !is GattLink.Ready } }
            if (dropped != null) return linkDown(record, phase, dropped)
        }
    }

    private fun StepRun.linkDown(record: Record, phase: String, state: GattLink): Boolean {
        val text = "the link went down $phase, ${since(record, phone.elapsedMillis())}: $state"
        record.links += text
        observe("$text; going to the restore")
        return false
    }

    private fun since(record: Record, at: Long): String =
        "+${at - record.run.answeredAt} ms after the start's answer" + (record.clockAnsweredAt?.let { ", +${at - it} ms after the time write's answer" } ?: "")

    private fun StepRun.summary(record: Record, percent: Int, duration: Int) {
        val run = record.run
        if (!run.handedOver) return
        say("SUMMARY (read on the pump; no conclusion drawn): a temporary basal of $percent % for $duration min; times are seconds after the start's answer")
        record.clockAnsweredAt?.let { say("  time write answered at ${seconds(it - run.answeredAt)} s") }
        for (phase in listOf(BEFORE, AFTER_SET, AFTER_RESTORE)) {
            val samples = record.phases[phase]
            if (samples.isNullOrEmpty()) {
                say("  $phase: no reads")
                continue
            }
            say("  $phase: " + samples.joinToString("; ") { sample ->
                val status = sample.status
                val shown = if (status == null) "no status"
                else "${status.tempBasalMinutesRemaining} min left, ${status.tempBasalPercent} %, ${if (with(TempBasalStep) { status.tempBasalRuns() }) "running" else "not running"}"
                "${seconds(sample.sinceStart)} s: $shown${sample.pumpTime?.let { ", pump time $it" } ?: ""}"
            })
        }
        val stoppedAt = run.stoppedAt
        say(
            if (stoppedAt == null) "  stop: no stop was answered in this run"
            else "  stop: answered at ${seconds(stoppedAt - run.answeredAt)} s; it ran ${(stoppedAt - run.answeredAt) / 1000} s, ${(stoppedAt - run.answeredAt) / 60_000} whole minutes, by the phone's clock"
        )
        val rows = record.rows
        if (rows == null) say("  event rows: not read")
        else {
            val ended = rows.firstOrNull { it.type == TEMP_BASAL_ENDED }
            say(ended?.let { "  newest type $TEMP_BASAL_ENDED row: value 2 reads ${it.value2} min (value 1 ${it.value1} %), sequence ${it.sequence}" } ?: "  no type $TEMP_BASAL_ENDED row among the newest ${rows.size} rows")
            val clockRows = rows.filter { it.type == DATE_SET || it.type == TIME_SET }
            say("  clock rows among the newest ${rows.size}: ${clockRows.size}" + clockRows.joinToString("") { "; type ${it.type} values ${it.value1} ${it.value2} ${it.value3}, sequence ${it.sequence}" })
        }
        say("  link: " + (record.links.ifEmpty { listOf("stayed ready through every watched read") }.joinToString("; ")))
    }

    private fun seconds(millis: Long): String = "${millis / 1000}.${(millis % 1000) / 100}"
}
