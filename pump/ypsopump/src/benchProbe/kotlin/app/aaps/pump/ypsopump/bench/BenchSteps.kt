package app.aaps.pump.ypsopump.bench

import app.aaps.pump.ypsopump.protocol.BasalProgram
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoDecoding
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import app.aaps.pump.ypsopump.protocol.YpsoFraming
import app.aaps.pump.ypsopump.protocol.YpsoLimits
import app.aaps.pump.ypsopump.protocol.YpsoSettings
import app.aaps.pump.ypsopump.protocol.ble.GattLink
import app.aaps.pump.ypsopump.protocol.ble.GattRead
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlin.math.abs

enum class CounterNeed { NONE, REQUIRED, OPTIONAL }

class BenchStep(
    val name: String,
    val answers: String,
    val writes: Boolean,
    val counter: CounterNeed,
    val arguments: List<ArgumentSpec> = emptyList(),
    val sends: String,
    val restores: String,
    val provokes139: Boolean = false,
    val run: suspend StepRun.() -> Unit
)

object BenchSteps {

    private val program = ArgumentSpec.Choice("program", BasalProgram.entries.map { it.name }, true, "the program to write, which must not be the active one")
    private val hour = ArgumentSpec.Number("hour", 0L..23L, true, "the hour of the program whose rate is written")
    private val rate = ArgumentSpec.Number("rate", 0L..YpsoLimits.HOURLY_RATE_MAX_CENTI_UNITS_PER_HOUR, true, "the rate to write, in centi-units per hour")
    private val screenSeconds = ArgumentSpec.Number("screenSeconds", 5L..300L, false, "seconds to look at the pump's screen before switching back", 30)
    private val clockChecksum = ArgumentSpec.Choice("clockChecksum", listOf("yes", "no"), true, "yes to append a checksum as fact C4 reports, no to send the bare bytes fact K1 reads")
    private val offsetMinutes = ArgumentSpec.Number("offsetMinutes", -120L..120L, true, "minutes added to the phone's time for the test write, 2 to 120 either way")
    private val idleSeconds = ArgumentSpec.Number("idleSeconds", 10L..3600L, false, "longest wait for the pump to end an idle link", 900)
    private val watchSeconds = ArgumentSpec.Number("watchSeconds", 5L..600L, false, "longest wait for the observed event", 60)
    private val floorJump = ArgumentSpec.Number("floorJump", 1L..1_000_000L, false, "how far each attempt raises the counter", 4096)
    private val attempts = ArgumentSpec.Number("attempts", 1L..4L, false, "selector writes at most", 3)
    private val jump = ArgumentSpec.Number("jump", 2L..1_000_000L, false, "how far above the accepted counter the second write goes", 1000)
    private val rebootBefore = ArgumentSpec.Number("rebootBefore", 0L..0xFFFF_FFFFL, true, "the reboot counter reboot-before printed")
    private val lastCounterBefore = ArgumentSpec.Number("lastCounterBefore", 1L..0xFFFF_FFFFL, true, "the last write counter reboot-before printed as accepted")
    private val lastReadCounter = ArgumentSpec.Number("lastReadCounter", 0L..Long.MAX_VALUE, true, "the last read counter a run printed under the previous key")

    val all: List<BenchStep> = listOf(
        BenchStep(
            name = "session", answers = "session check: connect, password, versions, one encrypted status read (facts G2-G5, A4, E2-E4, S1)",
            writes = false, counter = CounterNeed.NONE,
            sends = "access password; reads only", restores = "nothing changes"
        ) {
            for (characteristic in listOf(
                YpsoCharacteristic.SUPERVISOR_SOFTWARE_VERSION, YpsoCharacteristic.CONTROL_SERVICE_VERSION, YpsoCharacteristic.BASE_SERVICE_VERSION,
                YpsoCharacteristic.SETTINGS_SERVICE_VERSION, YpsoCharacteristic.HISTORY_SERVICE_VERSION
            )) {
                val read = session.pump.read(characteristic)
                if (read is GattRead.Value) say("  $characteristic: \"${String(read.bytes, Charsets.US_ASCII).trimEnd('\u0000')}\" (${read.bytes.hex()})")
            }
            val status = status()
            observe(if (status != null) "an encrypted status read opened under the key and decoded" else "no decoded status: see the lines above")
        },

        BenchStep(
            name = "close-without-disconnect", answers = "transport observation 1: does closing the GATT client without a disconnect end the link, and when does the pump advertise again",
            writes = false, counter = CounterNeed.NONE, arguments = listOf(watchSeconds),
            sends = "access password; reads only", restores = "nothing changes"
        ) {
            status()
            say("closing the GATT client without a disconnect call")
            session.close()
            val seen = advertisingWithin(args.number(watchSeconds))
            observe(seen?.let { "the pump advertised $it ms after the close" } ?: "the pump was not seen advertising within ${args.number(watchSeconds)} s of the close (the scan matches names starting YpsoPump_, fact G25)")
        },

        BenchStep(
            name = "idle-link", answers = "bench question 9 and transport observation 1: how long the pump keeps an idle link, and whether it advertises within 10 s after",
            writes = false, counter = CounterNeed.NONE, arguments = listOf(idleSeconds, watchSeconds),
            sends = "access password; one status read, then nothing", restores = "nothing changes"
        ) {
            status()
            val limit = args.number(idleSeconds)
            val started = phone.elapsedMillis()
            say("idle: no reads or writes for up to $limit s")
            val ended = withTimeoutOrNull(limit * 1000) { session.pump.link.first { it !is GattLink.Ready } }
            if (ended == null) {
                observe("the link was still ready after $limit s idle")
                return@BenchStep
            }
            observe("the link ended after ${phone.elapsedMillis() - started} ms idle: $ended")
            val seen = advertisingWithin(args.number(watchSeconds))
            observe(seen?.let { "the pump advertised $it ms after the link ended" } ?: "the pump was not seen advertising within ${args.number(watchSeconds)} s")
        },

        BenchStep(
            name = "drop-watch", answers = "transport observations 2 and 3: a disconnect callback when Bluetooth goes off or the phone leaves range, and the bond state while Bluetooth is off",
            writes = false, counter = CounterNeed.NONE, arguments = listOf(watchSeconds),
            sends = "access password; one status read, then nothing", restores = "nothing changes; switch Bluetooth back on afterwards"
        ) {
            status()
            val limit = args.number(watchSeconds) * 1000
            val started = phone.elapsedMillis()
            say("NOW: switch Bluetooth off, or carry the phone out of range, within ${args.number(watchSeconds)} s")
            var offAt: Long? = null
            var droppedAt: Long? = null
            while (phone.elapsedMillis() - started < limit) {
                val now = phone.elapsedMillis() - started
                if (offAt == null && !phone.bluetoothOn()) {
                    offAt = now
                    observe("Bluetooth off at +$now ms; link then ${session.pump.link.value}; bond state while off: ${session.bondState()}")
                }
                if (droppedAt == null && session.pump.link.value !is GattLink.Ready) {
                    droppedAt = now
                    observe("the link left ready at +$now ms: ${session.pump.link.value}")
                }
                val off = offAt
                if (droppedAt != null && (off != null || now - droppedAt >= SETTLE_MILLIS)) break
                if (off != null && droppedAt == null && now - off >= SETTLE_MILLIS) {
                    observe("no disconnect reached the transport within ${SETTLE_MILLIS / 1000} s of Bluetooth off; the link still reads ${session.pump.link.value}")
                    break
                }
                delay(POLL_MILLIS)
            }
            if (offAt == null && droppedAt == null) observe("neither Bluetooth off nor a drop within ${args.number(watchSeconds)} s")
        },

        BenchStep(
            name = "basal-rate", answers = "bench questions 1 and 2: is a rate write to the inactive program accepted, and does it read back",
            writes = true, counter = CounterNeed.REQUIRED, arguments = listOf(program, hour, rate),
            sends = "SETTING_ID GLB(1), GLB(14..61); SETTING_VALUE GLB(rate), then GLB(original)",
            restores = "writes the original rate back and reads it; a mismatch is the report's first line"
        ) {
            requireNoCartridge(status())
            val target = BasalProgram.valueOf(args.choice(program))
            val active = activeProgram() ?: throw ProbeRefusal("the active program did not read, so no rate was written")
            if (active == target) throw ProbeRefusal("program $target is active; this step writes only to the program that is not active")
            val id = (YpsoSettings.hourlyRateId(target, args.number(hour).toInt()) as YpsoEncoding.Ok).value
            val slot = "program $target hour %02d (setting $id)".format(args.number(hour))
            val original = readSetting(id) ?: throw ProbeRefusal("$slot did not read, so no rate was written")
            say("ORIGINAL: $slot holds $original cU/h")
            val wanted = args.number(rate)
            if (wanted == original) throw ProbeRefusal("$slot already holds $wanted cU/h; a write of the same value cannot be told from no write")
            val written = writeSetting(id, wanted, "rate write") ?: throw ProbeRefusal("the selector did not confirm setting $id, so no rate was written")
            observe("rate write of $wanted cU/h to $slot: ${SessionText.write(written)}")
            val readBack = readSetting(id)
            observe("read-back of $slot: ${readBack?.let { "$it cU/h" } ?: "no value"} (wrote $wanted, held $original)")
            if (readBack == original) say("the pump still holds the original; nothing to restore")
            else restoreSetting(id, original, slot, "cU/h")
            val after = activeProgram()
            if (after != active) observe("the active program reads $after after the step; it read $active before")
        },

        BenchStep(
            name = "program-switch", answers = "bench question 3: does writing setting 1 switch the program on the pump's screen",
            writes = true, counter = CounterNeed.REQUIRED, arguments = listOf(screenSeconds),
            sends = "SETTING_ID GLB(1); SETTING_VALUE GLB(3 or 10), then GLB(original); EVENT_INDEX GLB(0)",
            restores = "switches back to the original program and reads it; a mismatch is the report's first line"
        ) {
            requireNoCartridge(status())
            val active = activeProgram() ?: throw ProbeRefusal("the active program did not read, so nothing was written")
            val other = if (active == BasalProgram.A) BasalProgram.B else BasalProgram.A
            val written = writeSetting(YpsoSettings.ACTIVE_PROGRAM, other.wire, "program switch") ?: throw ProbeRefusal("the selector did not confirm setting 1, so nothing was written")
            observe("switch $active -> $other: ${SessionText.write(written)}")
            val readBack = activeProgram()
            observe("active program reads ${readBack ?: "nothing"} after the switch")
            if (readBack != active) {
                say("LOOK AT THE PUMP'S SCREEN NOW: does it show program $other? Note it with the time.")
                waitSeconds(args.number(screenSeconds), "for the operator to read the pump's screen")
                restoreSetting(YpsoSettings.ACTIVE_PROGRAM, active.wire, "the active program (setting 1)", "(3 = A, 10 = B)")
            } else say("the pump still runs $active; nothing to restore")
            newestEvents(NEWEST_ROWS)
        },

        BenchStep(
            name = "clock-date", answers = "bench question 4: is a date write accepted, and which type 12 row does it add",
            writes = true, counter = CounterNeed.REQUIRED, arguments = listOf(clockChecksum),
            sends = "SYSTEM_DATE year u16 LE, month, day (+ checksum if asked), the phone's date + 1 day, then the phone's date; EVENT_INDEX GLB(0)",
            restores = "writes the phone's date and reads it; a mismatch is the report's first line"
        ) {
            val checksum = args.choice(clockChecksum) == "yes"
            status()
            val now = phone.now()
            if (now.toLocalTime() !in CLOCK_WINDOW) throw ProbeRefusal("the phone's time ${now.toLocalTime()} is within 15 minutes of midnight (fact K2); run this step later")
            val before = date("pump date")
            time("pump time")
            say("phone: $now")
            val test = now.toLocalDate().plusDays(1)
            val written = session.write(YpsoCharacteristic.SYSTEM_DATE, ProbeEncoders.date(test, checksum), "test date $test")
            observe("date write of $test, checksum ${if (checksum) "appended" else "absent"}: ${SessionText.write(written)}")
            if (!session.linkReady) {
                observe("the link is ${session.pump.link.value} after the date write (fact K7)")
                if (!reopen()) {
                    report.restoreFailed("pump date unknown after a write of $test; it held ${before ?: "an unread date"} before. Set the date on the pump.")
                    return@BenchStep
                }
            }
            val readBack = date("pump date after the test write")
            observe("date reads ${readBack ?: "nothing"} after writing $test (it read $before)")
            if (readBack == before && before != null) say("the pump still holds its date; nothing to restore")
            else {
                val phoneDate = phone.now().toLocalDate()
                session.write(YpsoCharacteristic.SYSTEM_DATE, ProbeEncoders.date(phoneDate, checksum), "restore date $phoneDate")
                if (!session.linkReady && !reopen()) {
                    report.restoreFailed("pump date unknown after restoring $phoneDate; it held ${before ?: "an unread date"} before. Set the date on the pump.")
                    return@BenchStep
                }
                val restored = date("pump date after the restore")
                if (restored != phoneDate) report.restoreFailed("pump date now ${restored ?: "unknown"}; it held ${before ?: "an unread date"} before, the phone's date is $phoneDate. Set the date on the pump.")
            }
            newestEvents(NEWEST_ROWS)
        },

        BenchStep(
            name = "clock-time", answers = "bench question 5: is a time write accepted, and which type 13 row does it add",
            writes = true, counter = CounterNeed.REQUIRED, arguments = listOf(clockChecksum, offsetMinutes),
            sends = "SYSTEM_TIME hour, minute, second (+ checksum if asked), the phone's time + offsetMinutes, then the phone's time; EVENT_INDEX GLB(0)",
            restores = "writes the phone's time and reads it; more than $TIME_TOLERANCE_SECONDS s off is the report's first line"
        ) {
            val checksum = args.choice(clockChecksum) == "yes"
            val offset = args.number(offsetMinutes)
            if (abs(offset) < 2) throw ProbeRefusal("-e offsetMinutes must be at least 2 either way, so the change shows on the pump's screen")
            status()
            val now = phone.now()
            val test = now.plusMinutes(offset)
            if (now.toLocalTime() !in CLOCK_WINDOW || test.toLocalDate() != now.toLocalDate() || test.toLocalTime() !in CLOCK_WINDOW)
                throw ProbeRefusal("the phone's time ${now.toLocalTime()} plus $offset minutes comes within 15 minutes of midnight (fact K2); run this step later")
            val before = time("pump time")
            date("pump date")
            say("phone: $now")
            val testTime = test.toLocalTime().truncatedTo(ChronoUnit.SECONDS)
            val written = session.write(YpsoCharacteristic.SYSTEM_TIME, ProbeEncoders.time(testTime, checksum), "test time $testTime")
            observe("time write of $testTime, checksum ${if (checksum) "appended" else "absent"}: ${SessionText.write(written)}")
            if (!session.linkReady) {
                observe("the link is ${session.pump.link.value} after the time write (fact K7)")
                if (!reopen()) {
                    report.restoreFailed("pump time unknown after a write of $testTime; it held ${before ?: "an unread time"} before. Set the time on the pump.")
                    return@BenchStep
                }
            }
            val readBack = time("pump time after the test write")
            observe("time reads ${readBack ?: "nothing"} after writing $testTime (it read $before)")
            val phoneTime = phone.now().toLocalTime().truncatedTo(ChronoUnit.SECONDS)
            if (before != null && readBack != null && near(readBack, phoneTime)) say("the pump still holds the phone's time; nothing to restore")
            else {
                session.write(YpsoCharacteristic.SYSTEM_TIME, ProbeEncoders.time(phone.now().toLocalTime().truncatedTo(ChronoUnit.SECONDS), checksum), "restore time to the phone's")
                if (!session.linkReady && !reopen()) {
                    report.restoreFailed("pump time unknown after restoring the phone's time; it held ${before ?: "an unread time"} before. Set the time on the pump.")
                    return@BenchStep
                }
                val restored = time("pump time after the restore")
                val reference = phone.now().toLocalTime()
                if (restored == null || !near(restored, reference))
                    report.restoreFailed("pump time now ${restored ?: "unknown"} while the phone reads ${reference.truncatedTo(ChronoUnit.SECONDS)}; it held ${before ?: "an unread time"} before. Set the time on the pump.")
            }
            newestEvents(NEWEST_ROWS)
        },

        BenchStep(
            name = "counter-floor", answers = "establishes the write counter floor with event selector writes, for the next run's -e startCounter",
            writes = true, counter = CounterNeed.OPTIONAL, arguments = listOf(floorJump, attempts),
            sends = "EVENT_INDEX GLB(far index) at startCounter (default 1), then + floorJump per attempt",
            restores = "nothing to restore: the event selector is a read cursor", provokes139 = true
        ) {
            status()
            var counter = args.startCounter() ?: 1L
            val avoid = mutableSetOf<Long>()
            for (attempt in 1..args.number(attempts)) {
                say("attempt $attempt at write counter $counter: a counter below the floor is designed to return status 139")
                val witness = witnessedEventWrite("floor attempt $attempt", counter, avoid) ?: return@BenchStep
                avoid += witness.target
                if (witness.applied) {
                    observe("write counter $counter was accepted; the floor is $counter")
                    return@BenchStep
                }
                if (witness.after == null) return@BenchStep
                counter += args.number(floorJump)
            }
            observe("no attempt was accepted; the floor is above ${counter - args.number(floorJump)}")
        },

        BenchStep(
            name = "counter-jump", answers = "bench question 7: is a selector write whose counter is far above the last accepted one accepted",
            writes = true, counter = CounterNeed.REQUIRED, arguments = listOf(jump),
            sends = "EVENT_INDEX GLB(far index) at startCounter, then at startCounter + jump",
            restores = "nothing to restore: the event selector is a read cursor"
        ) {
            status()
            val base = args.startCounter()!!
            val first = witnessedEventWrite("baseline", base) ?: return@BenchStep
            if (!first.applied) {
                observe("the baseline at $base was not accepted, so the jump says nothing; run counter-floor first")
                return@BenchStep
            }
            val second = witnessedEventWrite("jump of ${args.number(jump)}", base + args.number(jump), setOf(first.target)) ?: return@BenchStep
            observe("a jump of ${args.number(jump)} from accepted $base: ${if (second.applied) "accepted" else second.classify()}")
        },

        BenchStep(
            name = "counter-reuse", answers = "bench question 8: does a selector write that reuses the last accepted counter return 139 and leave the selector",
            writes = true, counter = CounterNeed.REQUIRED,
            sends = "EVENT_INDEX GLB(far index) at startCounter, then GLB(another far index) at startCounter again",
            restores = "nothing to restore: the event selector is a read cursor", provokes139 = true
        ) {
            status()
            val base = args.startCounter()!!
            val first = witnessedEventWrite("baseline", base) ?: return@BenchStep
            if (!first.applied) {
                observe("the baseline at $base was not accepted, so a reuse says nothing; run counter-floor first")
                return@BenchStep
            }
            say("the next write reuses counter $base and is designed to return status 139")
            val reuse = witnessedEventWrite("reuse of $base", base, setOf(first.target)) ?: return@BenchStep
            observe("reused counter $base: ${SessionText.write(reuse.write)}; ${reuse.classify()}")
        },

        BenchStep(
            name = "reboot-before", answers = "bench question 6, first run: the reboot counter and an accepted write counter before a storage-mode reboot",
            writes = true, counter = CounterNeed.REQUIRED,
            sends = "EVENT_INDEX GLB(far index) at startCounter",
            restores = "nothing to restore: the event selector is a read cursor"
        ) {
            status() ?: return@BenchStep
            val base = args.startCounter()!!
            val witness = witnessedEventWrite("before reboot", base) ?: return@BenchStep
            if (!witness.applied) {
                observe("write counter $base was not accepted; run counter-floor first, then this step again")
                return@BenchStep
            }
            observe("reboot counter ${session.reboot}, write counter $base accepted")
            say("NEXT: reboot the pump by storage mode (fact R1), then run reboot-after with -e rebootBefore ${session.reboot} -e lastCounterBefore $base")
        },

        BenchStep(
            name = "reboot-after", answers = "bench question 6, second run: after a storage-mode reboot, is write counter 1 accepted, and if not, the counter after the old floor",
            writes = true, counter = CounterNeed.NONE, arguments = listOf(rebootBefore, lastCounterBefore),
            sends = "EVENT_INDEX GLB(far index) at write counter 1; if not accepted, at lastCounterBefore + 1",
            restores = "nothing to restore: the event selector is a read cursor", provokes139 = true
        ) {
            status() ?: return@BenchStep
            val previous = args.number(rebootBefore)
            if (session.reboot == previous) throw ProbeRefusal("the reboot counter still reads $previous: the pump has not rebooted, so nothing was written")
            observe("reboot counter $previous -> ${session.reboot}; read counter now ${session.firstReadCounter}")
            say("the next write uses counter 1 and returns status 139 if the floor survived the reboot")
            val first = witnessedEventWrite("counter 1 after reboot", 1) ?: return@BenchStep
            if (first.applied) {
                observe("write counter 1 was accepted after the reboot")
                return@BenchStep
            }
            val next = args.number(lastCounterBefore) + 1
            val second = witnessedEventWrite("counter $next after reboot", next, setOf(first.target)) ?: return@BenchStep
            observe("write counter 1 ${first.classify()}; write counter $next ${second.classify()}")
        },

        BenchStep(
            name = "key-change", answers = "bench question 11: is the first read counter under a new key lower than the last under the old key",
            writes = false, counter = CounterNeed.NONE, arguments = listOf(lastReadCounter),
            sends = "access password; one status read", restores = "nothing changes"
        ) {
            status() ?: return@BenchStep
            val old = args.number(lastReadCounter)
            val now = session.firstReadCounter!!
            observe("read counter $now under this key, reboot ${session.reboot}; the old key's last was $old: ${if (now < old) "lower" else "not lower"}")
        },

        BenchStep(
            name = "setting-selector-advance", answers = "bench question 12: after reading setting 14's value once, does the setting selector still read 14",
            writes = true, counter = CounterNeed.REQUIRED,
            sends = "SETTING_ID GLB(14) unless it already reads 14",
            restores = "nothing to restore: the setting selector is a read cursor"
        ) {
            status()
            if (!ensureSetting(14)) return@BenchStep
            val again = glb(YpsoCharacteristic.SETTING_ID, "setting selector, second read before the value")
            if (again != 14L) {
                observe("the setting selector moved to $again on a selector read alone; a value read cannot be judged")
                return@BenchStep
            }
            glb(YpsoCharacteristic.SETTING_VALUE, "setting 14 value")
            val after = glb(YpsoCharacteristic.SETTING_ID, "setting selector after the value read")
            observe("after one value read the setting selector reads ${after ?: "nothing"}: ${if (after == 14L) "it stayed" else if (after == 15L) "it advanced by one" else "unexplained"}")
        },

        BenchStep(
            name = "history-counts", answers = "bench questions 13 and 14: event, alarm and system history counts and indexes; run before and after an alarm or a system event",
            writes = false, counter = CounterNeed.NONE,
            sends = "access password; reads only", restores = "nothing changes"
        ) {
            status()
            for ((characteristic, label) in listOf(
                YpsoCharacteristic.EVENT_COUNT to "event count", YpsoCharacteristic.EVENT_INDEX to "event index",
                YpsoCharacteristic.ALARM_COUNT to "alarm count", YpsoCharacteristic.ALARM_INDEX to "alarm index",
                YpsoCharacteristic.SYSTEM_HISTORY_COUNT to "system count", YpsoCharacteristic.SYSTEM_HISTORY_INDEX to "system index"
            )) glb(characteristic, label)
        },

        BenchStep(
            name = "extended-read-interleave", answers = "bench question 25: does a read of the setting selector between frames 1 and 2 of a status read spoil the status read",
            writes = false, counter = CounterNeed.NONE,
            sends = "access password; reads only", restores = "nothing changes"
        ) {
            status("system status, uninterrupted")
            val statusFirst = session.pump.read(YpsoCharacteristic.SYSTEM_STATUS)
            val selectorFirst = session.pump.read(YpsoCharacteristic.SETTING_ID)
            if (statusFirst !is GattRead.Value || selectorFirst !is GattRead.Value) {
                observe("a first frame did not read; nothing to judge")
                return@BenchStep
            }
            val statusFrames = (YpsoFraming.totalFrames(statusFirst.bytes) as? YpsoDecoding.Ok)?.value ?: 0
            val selectorFrames = (YpsoFraming.totalFrames(selectorFirst.bytes) as? YpsoDecoding.Ok)?.value ?: 0
            val rest = mutableListOf<ByteArray>()
            repeat(maxOf(statusFrames, selectorFrames) - 1) {
                val frame = session.pump.read(YpsoCharacteristic.EXTENDED_READ)
                if (frame is GattRead.Value) rest += frame.bytes
            }
            observe("status read: ${interleaved(statusFirst.bytes, rest, statusFrames)}")
            observe("selector read: ${interleaved(selectorFirst.bytes, rest, selectorFrames)}")
            status("system status, uninterrupted, after")
        },

        BenchStep(
            name = "tag-flip", answers = "bench question 27: the final-frame code of a selector write whose tag has one byte flipped",
            writes = true, counter = CounterNeed.REQUIRED,
            sends = "EVENT_INDEX GLB(far index) with tag byte 0 flipped",
            restores = "nothing to restore: the event selector is a read cursor"
        ) {
            status()
            say("the next write carries a damaged tag and is built to fail authentication")
            val witness = witnessedEventWrite("damaged tag", tamper = true) ?: return@BenchStep
            observe("damaged tag: ${SessionText.write(witness.write)}; ${witness.classify()}")
            status("system status after the damaged write")
        }
    )

    /** Left out, with the reason, so the list shows what the probe does not ask. */
    val notCovered: List<String> = listOf(
        "bench questions 10, 15-18, 21-24, 26 and transport observations 4, 5 and 8: they need delivery, a pump-menu action that cannot be bounded, or a key exchange",
        "bench questions 19 and 20 and transport observations 7 and 9: the transport reaches only the characteristics in YpsoCharacteristic and exposes no service table; see the pull request",
        "transport observations 6 and 10: every step reports each GATT status (5 and 15 flagged) and the phone's Android version"
    )

    private fun StepRun.interleaved(first: ByteArray, rest: List<ByteArray>, frames: Int): String {
        if (frames < 1 || rest.size < frames - 1) return "too few frames to reassemble"
        val headers = (listOf(first) + rest.take(frames - 1)).joinToString(" ") { "0x%02x".format(it[0]) }
        return when (val message = YpsoFraming.reassemble(listOf(first) + rest.take(frames - 1))) {
            is YpsoDecoding.Failure -> "frames $headers do not reassemble: ${message.reason}"
            is YpsoDecoding.Ok      -> when (val opened = session.open(message.value)) {
                is YpsoDecoding.Ok      -> "frames $headers reassemble and open: body ${opened.value.body.hex()}"
                is YpsoDecoding.Failure -> "frames $headers reassemble but do not open: ${opened.reason}"
            }
        }
    }

    private suspend fun StepRun.restoreSetting(id: Int, original: Long, slot: String, unit: String) {
        val restored = writeSetting(id, original, "restore $slot")
        observe("restore of $original $unit: ${restored?.let { SessionText.write(it) } ?: "not sent: the selector did not confirm setting $id"}")
        val now = readSetting(id)
        if (now != original) report.restoreFailed("$slot now holds ${now?.let { "$it $unit" } ?: "an unknown value"}; it held $original $unit before")
        else observe("$slot holds $original $unit again")
    }

    private fun near(a: LocalTime, b: LocalTime): Boolean {
        val difference = abs(a.toSecondOfDay() - b.toSecondOfDay())
        return minOf(difference, 86_400 - difference) <= TIME_TOLERANCE_SECONDS
    }

    private val CLOCK_WINDOW = LocalTime.of(0, 15)..LocalTime.of(23, 45)
    private const val TIME_TOLERANCE_SECONDS = 5
    private const val NEWEST_ROWS = 3
    private const val POLL_MILLIS = 500L
    private const val SETTLE_MILLIS = 10_000L
}
