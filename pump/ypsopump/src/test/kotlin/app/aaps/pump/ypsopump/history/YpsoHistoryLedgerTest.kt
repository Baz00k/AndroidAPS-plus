package app.aaps.pump.ypsopump.history

import androidx.room.Room
import app.aaps.pump.ypsopump.Rig
import app.aaps.pump.ypsopump.clock.FakePhoneTime
import app.aaps.pump.ypsopump.link.EncryptedWrite
import app.aaps.pump.ypsopump.protocol.HistoryEvent
import app.aaps.pump.ypsopump.protocol.HistoryRow
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.BOLUS_START_STOP
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.EVENT_VALUE
import app.aaps.pump.ypsopump.protocol.YpsoChecksum
import app.aaps.pump.ypsopump.protocol.YpsoCommands
import app.aaps.pump.ypsopump.protocol.YpsoDecoding
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import app.aaps.pump.ypsopump.protocol.YpsoHistory
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneOffset

/** The ledger fed by real scans of the emulated pump, on a Room database in a file, as the app keeps it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YpsoHistoryLedgerTest {

    private val context = RuntimeEnvironment.getApplication()
    private val open = mutableListOf<YpsoHistoryDatabase>()

    @After
    fun tearDown() {
        open.forEach { it.close() }
        context.deleteDatabase(FILE)
    }

    private fun database(): YpsoHistoryDatabase =
        Room.databaseBuilder(context, YpsoHistoryDatabase::class.java, FILE).allowMainThreadQueries().build().also { open += it }

    private inner class Bench(val test: TestScope, limits: ScanLimits, private val keep: Int) {

        var radio: ScanRadio? = null
        val rig = Rig(test, wrap = { emulator -> ScanRadio(emulator).also { radio = it } })
        var database = database()
        var ledger = YpsoHistoryLedger(database, keep)
        private val scanner = YpsoHistoryScanner(rig.link, rig.session, FakePhoneTime(::phoneNow, { test.testScheduler.currentTime }), limits)
        val serial: String get() = rig.pump.serial
        private var pumpAhead = 0L

        fun phoneNow(): Long = Rig.PHONE_START + test.testScheduler.currentTime

        fun pumpWall(): LocalDateTime = LocalDateTime.ofEpochSecond(Math.floorDiv(phoneNow() + pumpAhead, 1000L), 0, ZoneOffset.UTC)

        /** One scan from where the ledger says, recorded. An unsettled scan is scanned again. */
        suspend fun cycle(): Recorded {
            repeat(MAX_UNSETTLED) {
                val from = ledger.next(serial)
                val scan = scanner.scan(from)
                if (scan !is HistoryScan.Unsettled) return ledger.record(serial, from, scan)
                delay(1_000)
            }
            error("every scan was unsettled")
        }

        /** Cycles until no backlog is left. */
        suspend fun drain(): List<Recorded> {
            val all = mutableListOf(cycle())
            while (all.last().next is ScanFrom.Resume) {
                check(all.size < MAX_CYCLES) { "the backlog never ended" }
                all += cycle()
            }
            return all
        }

        /** A new process: the same database file, nothing else carried over. */
        fun reopen() {
            database.close()
            database = database()
            ledger = YpsoHistoryLedger(database, keep)
        }

        fun setPumpClock(wall: LocalDateTime) {
            pumpAhead += java.time.Duration.between(pumpWall(), wall).toMillis()
            assertThat(rig.pump.setClockOnPump(wall)).isTrue()
        }

        suspend fun bolus(units: Double): Long {
            val at = phoneNow()
            assertThat(rig.pump.bolusOnPump(units)).isTrue()
            awaitPump { !it.bolusRunning }
            return at
        }

        suspend fun awaitPump(what: (app.aaps.core.interfaces.pump.emulator.EmulatedPumpState) -> Boolean) {
            repeat(MAX_WAITS) {
                if (what(rig.emulator.state())) return
                delay(1_000)
            }
            error("the pump never got there")
        }

        fun handleAll() {
            while (true) {
                val page = ledger.unhandled(serial)
                if (page.isEmpty()) return
                page.forEach { assertThat(ledger.markHandled(it.key, it.revision, RowHandling.IGNORED)).isTrue() }
            }
        }

        suspend fun squareBolus(centiUnits: Int, minutes: Int) =
            assertThat(rig.link.write(BOLUS_START_STOP, (YpsoCommands.extendedBolus(centiUnits, minutes) as YpsoEncoding.Ok).value)).isEqualTo(EncryptedWrite.Accepted)

        /** Cycles every five minutes for [minutes], and returns every row that came out new or changed. */
        suspend fun cycleFor(minutes: Int): List<LedgerRow> = (0 until minutes / 5).flatMap {
            delay(5 * 60_000L)
            cycle().let { it.new + it.changed }
        }

        fun stopAndRun(times: Int) = repeat(times) {
            assertThat(rig.pump.suspendOnPump(true)).isTrue()
            assertThat(rig.pump.suspendOnPump(false)).isTrue()
        }
    }

    private suspend fun TestScope.bench(limits: ScanLimits = ScanLimits(), keep: Int = YpsoHistoryLedger.KEEP_BELOW_CURSOR): Bench =
        Bench(this, limits, keep).also { it.rig.pair() }

    private fun LedgerRow.event(): HistoryEvent = (YpsoHistory.classify(row) as YpsoDecoding.Ok).value

    private fun List<Recorded>.new(): List<LedgerRow> = flatMap { it.new }

    private fun assertPlacedAt(row: LedgerRow, phone: Long) {
        assertWithMessage("time of ${row.row}").that(row.time).isNotNull()
        assertWithMessage("time of ${row.row}").that(row.time!! - phone).isIn(-1_000L..1_000L)
    }

    @Test
    fun `a rewritten row is waiting again for its import, and an import of its old revision is refused`() = runTest {
        val bench = bench()
        bench.cycle()
        assertThat(bench.rig.pump.bolusOnPump(10.0)).isTrue()
        val running = bench.cycle().new.single()
        assertThat(bench.ledger.markHandled(running.key, running.revision, RowHandling.IGNORED)).isTrue()
        assertThat(bench.ledger.unhandled(bench.serial)).isEmpty()

        bench.awaitPump { !it.bolusRunning }
        val finished = bench.cycle().changed.single()

        assertThat(bench.ledger.unhandled(bench.serial)).containsExactly(finished)
        assertThat(bench.ledger.markHandled(running.key, running.revision, RowHandling.IMPORTED)).isFalse()
        assertThat(bench.ledger.markHandled(finished.key, finished.revision, RowHandling.IMPORTED)).isTrue()
        assertThat(bench.ledger.unhandled(bench.serial)).isEmpty()
    }

    @Test
    fun `a clock set back with no change row leaves the rows before it without a time`() = runTest {
        val bench = bench()
        bench.cycle()
        bench.bolus(1.0)
        delay(5 * 60_000L)
        assertThat(bench.rig.pump.driftClock(-15 * 60_000L)).isTrue()
        delay(60_000L)
        val after = bench.bolus(2.0)
        delay(30 * 60_000L)

        val recorded = bench.cycle()

        assertThat(recorded.new.map { it.row.value1 }).containsExactly(100, 200).inOrder()
        assertThat(recorded.new.first().time).isNull()
        assertPlacedAt(recorded.new.last(), after)
    }

    @Test
    fun `a row the pump clock puts in the phone's future gets no time`() = runTest {
        val bench = bench()
        bench.cycle()
        bench.bolus(1.0)
        assertThat(bench.rig.pump.driftClock(-60 * 60_000L)).isTrue()

        val recorded = bench.cycle()

        assertThat(recorded.new.single().time).isNull()
        assertThat(recorded.next).isEqualTo(ScanFrom.Cursor(recorded.new.single().key.sequence))
    }

    @Test
    fun `a row without a time that is still read gets its time once the chain places it, as a change`() = runTest {
        val bench = bench()
        val anchor = (bench.cycle().next as ScanFrom.Cursor).sequence
        assertThat(bench.rig.pump.tempBasalOnPump(150, 60)).isTrue()
        val held = bench.cycle().new.single()
        val at = bench.bolus(1.0)
        assertThat(bench.rig.pump.driftClock(-60 * 60_000L)).isTrue()
        val unplaced = bench.cycle().new.single()
        assertThat(unplaced.time).isNull()
        assertThat(bench.ledger.next(bench.serial)).isEqualTo(ScanFrom.Cursor(anchor))
        assertThat(bench.rig.pump.driftClock(60 * 60_000L)).isTrue()

        val placed = bench.cycle()

        assertThat(placed.changed.map { it.key }).containsExactly(unplaced.key)
        assertPlacedAt(placed.changed.single(), at)
        assertThat(placed.changed.single().revision).isEqualTo(1)
    }

    @Test
    fun `a resume point that was lost starts again from the cursor and reports no row twice`() = runTest {
        val bench = bench(ScanLimits(maxRows = 5))
        bench.cycle()
        repeat(4) { bench.stopAndRun(2) }
        val first = bench.cycle()
        assertThat(first.next).isInstanceOf(ScanFrom.Resume::class.java)
        bench.stopAndRun(3)

        val lost = bench.ledger.record(bench.serial, first.next, HistoryScan.ResumeLost("test"))
        assertThat(lost.next).isInstanceOf(ScanFrom.Cursor::class.java)
        val rest = bench.drain()

        val sequences = (listOf(first, lost) + rest).new().map { it.key.sequence }
        assertThat(sequences).containsNoDuplicates()
        assertThat(sequences).hasSize(4 * 4 + 3 * 2)
    }

    @Test
    fun `the cursor's row replaced by another of the same sequence starts a new generation, anchored by the next scan`() = runTest {
        val bench = bench()
        bench.cycle()
        bench.stopAndRun(1)
        val cursor = (bench.cycle().next as ScanFrom.Cursor).sequence
        val stored = bench.database.storedRow(RowKey(bench.serial, 1, cursor))!!
        bench.database.ledgerDao().update(listOf(stored.copy(pumpSeconds = stored.pumpSeconds - 3600)))
        bench.stopAndRun(1)

        val renewed = bench.cycle()
        val anchored = bench.cycle()

        assertThat(renewed.notes).containsExactly(LedgerNote.GENERATION_CHANGED)
        assertThat(renewed.next).isEqualTo(ScanFrom.Newest)
        assertThat(anchored.notes).containsExactly(LedgerNote.ANCHORED)
        assertThat(renewed.new + anchored.new).isEmpty()
        val head = (anchored.next as ScanFrom.Cursor).sequence
        assertThat(head).isGreaterThan(cursor)
        bench.bolus(1.0)
        val after = bench.cycle().new.single()
        assertThat(after.key.generation).isEqualTo(2)
        assertThat(after.key.sequence).isGreaterThan(head)
    }

    @Test
    fun `a square bolus running below the newest row at the first scan comes out when it has ended`() = runTest {
        val bench = bench()
        bench.squareBolus(300, 60)
        assertThat(bench.rig.pump.tempBasalOnPump(150, 30)).isTrue()

        val anchored = bench.cycle()
        val later = bench.cycleFor(90)

        assertThat(anchored.notes).containsExactly(LedgerNote.ANCHORED)
        assertThat((anchored.new + later).map { it.event() }).contains(HistoryEvent.ExtendedBolusDone(300, 60))
    }

    @Test
    fun `a square bolus running at the newest row at the first scan comes out when it has ended, after newer rows that settle`() = runTest {
        val bench = bench()
        bench.squareBolus(300, 60)
        bench.cycle()
        assertThat(bench.rig.pump.tempBasalOnPump(150, 15)).isTrue()

        val later = bench.cycleFor(90)

        assertThat(later.map { it.event() }).contains(HistoryEvent.ExtendedBolusDone(300, 60))
    }

    @Test
    fun `a square bolus running below the newest row when a new generation starts comes out when it has ended`() = runTest {
        val bench = bench()
        bench.cycle()
        bench.squareBolus(300, 60)
        val pump = bench.database.pumpState(bench.serial)!!
        bench.database.ledgerDao().savePump(pump.copy(cursor = pump.cursor + 1_000))
        assertThat(bench.rig.pump.tempBasalOnPump(150, 30)).isTrue()

        val renewed = bench.cycle()
        val later = bench.cycleFor(90)

        assertThat(renewed.notes).contains(LedgerNote.GENERATION_CHANGED)
        assertThat((renewed.new + later).map { it.event() }).contains(HistoryEvent.ExtendedBolusDone(300, 60))
    }

    /**
     * The pump writes a daily total stamped with the start of its day, here above a date set forward, where the date set
     * is placed later than the total's stamp. The radio turns the Run row into that daily total.
     */
    @Test
    fun `a backlog resumed at a daily total places the rows below it`() = runTest {
        val bench = bench(ScanLimits(maxRows = 2))
        val anchor = (bench.cycle().next as ScanFrom.Cursor).sequence
        val before = bench.bolus(1.0)
        delay(10 * 60_000L)
        val nextDay = bench.phoneNow()
        bench.setPumpClock(bench.pumpWall().plusDays(1))
        val dayStart = bench.pumpWall().toLocalDate().atStartOfDay()
        delay(5 * 60_000L)
        val stopped = bench.phoneNow()
        bench.stopAndRun(1)
        bench.radio!!.rewrite = { characteristic, _, body -> if (characteristic == EVENT_VALUE) dailyTotalForRun(body, anchor, dayStart) else null }
        delay(5 * 60_000L)
        bench.bolus(1.5)

        val recorded = bench.drain()

        val point = (recorded.first().next as ScanFrom.Resume).point
        assertThat(bench.database.storedRow(RowKey(bench.serial, 1, point.rowSequence))!!.type).isEqualTo(HistoryPlacing.DAILY_TOTAL)
        val rows = recorded.new()
        assertPlacedAt(rows.single { it.row.type == STOP_OR_RUN }, stopped)
        assertPlacedAt(rows.single { it.row.type == DATE_SET }, nextDay)
        assertPlacedAt(rows.single { it.row.type == BOLUS_DONE && it.row.value1 == 100 }, before)
        assertThat(recorded.flatMap { it.new + it.changed }.map { it.time }).doesNotContain(null)
    }

    @Test
    fun `a row rewritten into a type outside its family is a change, not another ring`() = runTest {
        val bench = bench()
        bench.cycle()
        assertThat(bench.rig.pump.tempBasalOnPump(150, 30)).isTrue()
        val held = bench.cycle().new.single()
        val stored = bench.database.storedRow(held.key)!!
        bench.database.ledgerDao().update(listOf(stored.copy(type = 2, value1 = 100)))

        val recorded = bench.cycle()

        assertThat(recorded.notes).isEmpty()
        assertThat(recorded.changed.map { it.key to it.event() }).containsExactly(held.key to HistoryEvent.TempBasalStarted(150, 30))
    }

    @Test
    fun `a temporary basal row the pump never finishes holds the cursor for its minutes and the settling hour`() {
        val row = LedgerRowEntity(
            serial = "1", generation = 1, sequence = 5, pumpSeconds = 0, type = 9, value1 = 150, value2 = 30, value3 = 0,
            placedAt = 1_000_000L, offsetMillis = 0, importable = true, revision = 0, handledRevision = null, handling = null, pending = true, firstSeenAt = 0
        )
        val end = 1_000_000L + 30 * 60_000L + YpsoHistoryLedger.SETTLE_MILLIS

        assertThat(YpsoHistoryLedger.settled(row, end - 1)).isFalse()
        assertThat(YpsoHistoryLedger.settled(row, end)).isTrue()
        assertThat(YpsoHistoryLedger.settled(row.copy(type = 19), end)).isFalse()
    }

    @Test
    fun `a finished row at the cursor that reads differently comes out as changed`() = runTest {
        val bench = bench()
        bench.cycle()
        bench.bolus(1.0)
        val bolus = bench.cycle().new.single()
        assertThat(bench.ledger.next(bench.serial)).isEqualTo(ScanFrom.Cursor(bolus.key.sequence))
        val stored = bench.database.storedRow(bolus.key)!!
        bench.database.ledgerDao().update(listOf(stored.copy(value1 = 90)))

        val recorded = bench.cycle()

        assertThat(recorded.changed.map { it.key to it.row.value1 }).containsExactly(bolus.key to 100)
    }

    @Test
    fun `a cursor the ledger or the ring no longer bears out, or a stored row the ring contradicts, starts a new generation`() = runTest {
        val contradictions = mapOf<String, suspend Bench.() -> Unit>(
            "the cursor's row gone from the ledger" to {
                val pump = database.pumpState(serial)!!
                database.ledgerDao().pruneGenerationFrom(serial, pump.generation, pump.cursor)
                stopAndRun(1)
            },
            "the cursor above the newest row" to {
                val pump = database.pumpState(serial)!!
                database.ledgerDao().savePump(pump.copy(cursor = pump.cursor + 1_000))
                bolus(1.0)
            },
            "a stored row above the cursor differs" to {
                assertThat(rig.pump.tempBasalOnPump(150, 30)).isTrue()
                val stored = database.storedRow(cycle().new.single().key)!!
                database.ledgerDao().update(listOf(stored.copy(pumpSeconds = stored.pumpSeconds - 3600)))
            }
        )
        for ((name, contradict) in contradictions) {
            val bench = bench()
            bench.cycle()
            val generation = bench.database.pumpState(bench.serial)!!.generation
            bench.contradict()

            val renewed = bench.cycle()

            assertWithMessage(name).that(renewed.notes).contains(LedgerNote.GENERATION_CHANGED)
            assertWithMessage(name).that(renewed.new + renewed.changed).isEmpty()
            assertWithMessage(name).that(bench.database.pumpState(bench.serial)!!.generation).isEqualTo(generation + 1)
        }
    }

    @Test
    fun `the same scan recorded twice reports nothing the second time`() = runTest {
        val bench = bench()
        bench.cycle()
        assertThat(bench.rig.pump.tempBasalOnPump(150, 30)).isTrue()
        bench.bolus(1.0)
        val from = bench.ledger.next(bench.serial)
        val scan = YpsoHistoryScanner(bench.rig.link, bench.rig.session, FakePhoneTime(bench::phoneNow, { bench.test.testScheduler.currentTime })).scan(from)

        val once = bench.ledger.record(bench.serial, from, scan)
        val twice = bench.ledger.record(bench.serial, from, scan)

        assertThat(once.new).hasSize(2)
        assertThat(once.next).isEqualTo(from)
        assertThat(twice.notes).isEmpty()
        assertThat(twice.new).isEmpty()
        assertThat(twice.changed).isEmpty()
        assertThat(bench.ledger.unhandled(bench.serial)).isEqualTo(once.new)
    }

    @Test
    fun `a scan that did not start where the ledger says records nothing`() = runTest {
        val bench = bench()
        bench.cycle()
        bench.stopAndRun(1)
        val from = bench.ledger.next(bench.serial)
        val scanner = YpsoHistoryScanner(bench.rig.link, bench.rig.session, FakePhoneTime(bench::phoneNow, { bench.test.testScheduler.currentTime }))
        val first = scanner.scan(from)
        val second = scanner.scan(from)
        assertThat(bench.ledger.record(bench.serial, from, first).next).isNotEqualTo(from)

        val late = bench.ledger.record(bench.serial, from, second)
        val newest = bench.ledger.record(bench.serial, ScanFrom.Newest, scanner.scan(ScanFrom.Newest))

        assertThat(late.notes).containsExactly(LedgerNote.STALE)
        assertThat(newest.notes).containsExactly(LedgerNote.STALE)
        assertThat(bench.database.pumpState(bench.serial)!!.generation).isEqualTo(1)
        bench.stopAndRun(1)
        assertThat(bench.cycle().new).hasSize(2)
    }

    @Test
    fun `a row that does not decode holds the cursor above the rows below it`() = runTest {
        val bench = bench()
        val anchor = (bench.cycle().next as ScanFrom.Cursor).sequence
        bench.stopAndRun(3)
        bench.radio!!.reads.clear()
        bench.radio!!.rewrite = { characteristic, ordinal, body ->
            if (characteristic == EVENT_VALUE && ordinal == 4) body.copyOf().also { it[4] = (it[4] + 1).toByte() } else null
        }

        val recorded = bench.cycle()
        assertThat(recorded.notes).containsExactly(LedgerNote.UNREADABLE)
        assertThat(recorded.new).hasSize(3)
        assertThat(recorded.next).isEqualTo(ScanFrom.Cursor(anchor))

        bench.radio!!.rewrite = { _, _, _ -> null }
        val healed = bench.cycle()
        assertThat(healed.new).hasSize(3)
        assertThat(healed.next).isEqualTo(ScanFrom.Cursor(recorded.new.last().key.sequence))
    }

    @Test
    fun `the table keeps the rows below the cursor it is told to, however long the pump is used`() = runTest {
        val keep = 20
        val bench = bench(keep = keep)
        bench.cycle()
        repeat(30) {
            bench.stopAndRun(5)
            bench.drain()
            bench.handleAll()
        }
        bench.cycle()
        assertThat(bench.database.rowCount(bench.serial)).isEqualTo(keep + 1)
    }

    @Test
    fun `a row waiting for its import is kept however far the cursor has passed it`() = runTest {
        val keep = 5
        val bench = bench(keep = keep)
        bench.cycle()
        bench.bolus(1.0)
        val waiting = bench.drain().new().single()
        repeat(3) {
            bench.stopAndRun(5)
            bench.drain().new().forEach { assertThat(bench.ledger.markHandled(it.key, it.revision, RowHandling.IGNORED)).isTrue() }
        }

        assertThat(bench.ledger.unhandled(bench.serial)).containsExactly(waiting)
        assertThat(bench.ledger.markHandled(waiting.key, waiting.revision, RowHandling.IMPORTED)).isTrue()
        bench.stopAndRun(1)
        bench.drain()
        assertThat(bench.database.storedRow(waiting.key)).isNull()
    }

    @Test
    fun `earlier generations are pruned to the same bound`() = runTest {
        val keep = 5
        val bench = bench(keep = keep)
        repeat(4) {
            bench.cycle()
            bench.stopAndRun(5)
            bench.drain()
            bench.handleAll()
            val pump = bench.database.pumpState(bench.serial)!!
            bench.database.ledgerDao().savePump(pump.copy(cursor = pump.cursor + 1_000))
        }
        bench.cycle()

        assertThat(bench.database.pumpState(bench.serial)!!.generation).isEqualTo(5)
        assertThat(bench.database.rowCount(bench.serial)).isAtMost(1 + 2 * keep)
    }

    @Test
    fun `every statement the ledger runs searches by key`() = runTest {
        val db = database()
        val statements = listOf(
            LedgerSql.PUMP, LedgerSql.ROW, LedgerSql.ROWS_BETWEEN, LedgerSql.ROWS_ABOVE, LedgerSql.MARK_HANDLED, LedgerSql.PENDING,
            LedgerSql.LOWEST_PLACING_FROM, LedgerSql.FIRST_PRUNABLE_BELOW_CURSOR, LedgerSql.FIRST_PRUNABLE_OLDER, LedgerSql.PRUNE_GENERATION_FROM, LedgerSql.PRUNE_GENERATIONS_BELOW,
            LedgerSql.NEXT_OF_TYPE, LedgerSql.OF_TYPES, LedgerSql.FORGET_ROWS, LedgerSql.FORGET_PUMP
        )
        statements.forEach { sql ->
            val bound = sql.replace(Regex(":[a-z]+"), "1")
            val plan = db.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN $bound").use { cursor ->
                generateSequence { if (cursor.moveToNext()) cursor.getString(cursor.getColumnIndexOrThrow("detail")) else null }.toList()
            }
            assertWithMessage(sql).that(plan).isNotEmpty()
            plan.forEach { assertWithMessage(sql).that(it).doesNotContain("SCAN") }
            if (sql == LedgerSql.PENDING) assertWithMessage(sql).that(plan.joinToString()).contains("index_ypso_history_rows_serial_pending_generation_sequence")
        }
    }

    @Test
    fun `forgetting a pump drops its rows and state, so the next scan anchors afresh, and leaves other pumps alone`() = runTest {
        val bench = bench()
        bench.cycle()
        bench.bolus(1.0)
        bench.cycle()
        val otherPump = LedgerPumpEntity("10999999", 1, 5, null, null, null, null)
        bench.database.ledgerDao().savePump(otherPump)

        bench.ledger.forget(bench.serial)

        assertThat(bench.ledger.next(bench.serial)).isEqualTo(ScanFrom.Newest)
        assertThat(bench.database.rowCount(bench.serial)).isEqualTo(0)
        assertThat(bench.ledger.unhandled(bench.serial)).isEmpty()
        assertThat(bench.database.pumpState("10999999")).isEqualTo(otherPump)
        val again = bench.cycle()
        assertThat(again.notes).containsExactly(LedgerNote.ANCHORED)
        assertThat(again.new).isEmpty()
    }

    @Test
    fun `a row remembers the type it was imported as, through rewrites and ignored revisions`() = runTest {
        val bench = bench()
        bench.cycle()
        bench.bolus(1.0)
        val row = bench.cycle().new.single()
        assertThat(row.importedType).isNull()
        assertThat(bench.ledger.markHandled(row.key, row.revision, RowHandling.IMPORTED)).isTrue()
        val stored = bench.database.storedRow(row.key)!!
        bench.database.ledgerDao().update(listOf(stored.copy(value1 = 90)))

        val changed = bench.cycle().changed.single()
        assertThat(changed.importedType).isEqualTo(2)
        assertThat(bench.ledger.markHandled(changed.key, changed.revision, RowHandling.IGNORED)).isTrue()
        assertThat(bench.database.storedRow(row.key)!!.importedType).isEqualTo(2)
    }

    @Test
    fun `the next row of a type is found above a row, in its generation only`() = runTest {
        val bench = bench()
        bench.cycle()
        bench.stopAndRun(2)
        val rows = bench.cycle().new
        val stop = rows.first()

        assertThat(bench.ledger.nextOfType(stop.key, 14)).isEqualTo(rows[1])
        assertThat(bench.ledger.nextOfType(rows.last().key, 14)).isNull()
        assertThat(bench.ledger.nextOfType(stop.key.copy(generation = 2), 14)).isNull()
    }

    @Test
    fun `a database of version 1 opens with its rows, which have been imported as nothing`() = runTest {
        context.deleteDatabase(FILE)
        val schema = org.json.JSONObject(java.io.File("schemas/app.aaps.pump.ypsopump.history.YpsoHistoryDatabase/1.json").readText()).getJSONObject("database")
        context.openOrCreateDatabase(FILE, 0, null).use { db ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                entity.optJSONArray("indices")?.let { indices -> for (j in 0 until indices.length()) db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table)) }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.execSQL(
                "INSERT INTO ypso_history_rows VALUES ('10000042', 1, 7, 842796136, 2, 150, 0, 0, 1797314400000, 0, 1, 0, NULL, NULL, 1, 1797314400000)"
            )
            db.version = 1
        }

        val db = database()
        val ledger = YpsoHistoryLedger(db)
        val row = ledger.unhandled("10000042").single()

        assertThat(row.row.value1).isEqualTo(150)
        assertThat(row.importedType).isNull()
        assertThat(ledger.markHandled(row.key, row.revision, RowHandling.IMPORTED)).isTrue()
        assertThat(db.storedRow(row.key)!!.importedType).isEqualTo(2)
    }

    private companion object {

        const val BOLUS_DONE = 2
        const val DATE_SET = 12
        const val STOP_OR_RUN = 14
        const val RUN = 10

        /** The body of a Run row above [above] as a daily total stamped [stamp], with its sequence and ring index. */
        fun dailyTotalForRun(body: ByteArray, above: Long, stamp: LocalDateTime): ByteArray? {
            val row = (YpsoHistory.decodeRow(body) as? YpsoDecoding.Ok)?.value ?: return null
            if (row.type != STOP_OR_RUN || row.value1 != RUN || row.sequence <= above) return null
            val payload = body.copyOf(17)
            val seconds = java.time.Duration.between(HistoryRow.PUMP_EPOCH, stamp).seconds
            for (i in 0 until 4) payload[i] = (seconds ushr (8 * i)).toByte()
            payload[4] = HistoryPlacing.DAILY_TOTAL.toByte()
            for (i in 5 until 11) payload[i] = 0
            return YpsoChecksum.append(payload)
        }

        const val FILE = "ypso_history_test.db"
        const val MAX_UNSETTLED = 5
        const val MAX_WAITS = 3 * 3600
        const val MAX_CYCLES = 50
    }
}
