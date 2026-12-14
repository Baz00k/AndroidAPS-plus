package app.aaps.pump.ypsopump.bench

import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import kotlinx.coroutines.CancellationException

/**
 * Runs the one step a run names against a bench pump connected to no one. Every refusal happens before the first
 * byte is sent. The report holds no key, address, password or serial.
 */
class BenchProbe(private val transport: YpsoBleTransport, private val phone: BenchPhone, private val sink: (String) -> Unit = {}) {

    suspend fun run(raw: Map<String, String>): BenchReport {
        val report = BenchReport(sink)
        val args = BenchArguments(raw)
        report.line("YpsoPump bench probe; phone Android ${phone.androidVersion}; phone clock ${phone.now()}")
        val step = BenchSteps.all.firstOrNull { it.name == args.step }
        if (step == null) {
            args.step?.let { report.line("no step is called \"$it\"") }
            listSteps(report)
            report.line("nothing was sent")
            return report
        }
        report.line("step ${step.name}: ${step.answers}")
        val session = try {
            prepare(step, args, report)
        } catch (e: ProbeRefusal) {
            report.line("REFUSED: ${e.message}")
            report.line("nothing was sent; no write counter used this run")
            return report
        }
        if (step.provokes139) report.line("this step is designed to provoke final-frame status 139 (write counter below the floor)")
        try {
            if (session.open()) step.run(StepRun(session, args))
            else report.line("the link did not become ready; nothing else was sent")
        } catch (e: ProbeRefusal) {
            report.line("REFUSED: ${e.message}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report.line("STOPPED by ${e::class.simpleName}")
        } finally {
            session.close()
            footer(session, args, report)
        }
        return report
    }

    private fun prepare(step: BenchStep, args: BenchArguments, report: BenchReport): BenchSession {
        if (step.writes && !args.benchStatement)
            throw ProbeRefusal("step ${step.name} writes to the pump; state that it is a bench pump connected to no one with -e ${BenchArgumentNames.BENCH} $BENCH_STATEMENT")
        val key = args.key()
        val address = args.address()
        val startCounter = args.startCounter()
        if (step.counter == CounterNeed.REQUIRED && startCounter == null)
            throw ProbeRefusal("step ${step.name} needs -e ${BenchArgumentNames.START_COUNTER}: the last write counter a run printed plus one, or what counter-floor established")
        step.arguments.forEach { args.check(it) }
        return BenchSession(transport, key, address, report, phone, step.writes, startCounter.takeIf { step.counter != CounterNeed.NONE })
    }

    private fun footer(session: BenchSession, args: BenchArguments, report: BenchReport) {
        report.line("firmware ${session.firmware ?: "not read"}; phone Android ${phone.androidVersion}")
        report.line("counters seen: reboot ${session.reboot ?: "not read"}, read counter first ${session.firstReadCounter ?: "-"} last ${session.lastReadCounter ?: "-"}")
        val last = session.highestWriteCounter
        if (last != null) report.line("LAST WRITE COUNTER USED: $last; next run: -e ${BenchArgumentNames.START_COUNTER} ${last + 1}")
        else report.line("no write counter used this run${args.startCounter()?.let { "; next run can still use -e ${BenchArgumentNames.START_COUNTER} $it" } ?: ""}")
    }

    private fun listSteps(report: BenchReport) {
        report.line("steps (one per run, -e ${BenchArgumentNames.STEP} <name>):")
        BenchSteps.all.forEach { step ->
            val needs = buildList {
                if (step.writes) add("-e ${BenchArgumentNames.BENCH} $BENCH_STATEMENT")
                if (step.counter == CounterNeed.REQUIRED) add("-e ${BenchArgumentNames.START_COUNTER} <n>")
                step.arguments.forEach { add("-e ${it.name} <${if (it.required) "required" else "optional"}>") }
            }
            report.line("  ${step.name}: ${step.answers}${if (needs.isEmpty()) "" else "; needs ${needs.joinToString(" ")}"}")
        }
        report.line("every step needs -e ${BenchArgumentNames.KEY} <64 hex> -e ${BenchArgumentNames.ADDRESS} <AA:BB:CC:DD:EE:FF>")
        BenchSteps.notCovered.forEach { report.line("not covered: $it") }
    }
}
