package app.aaps.plus.closedloop.sim.data

import java.io.File
import java.util.Locale

/** Invented people in the layouts of the public studies. No value comes from a real one. */
internal object StudyFixtures {

    const val AZT1D_HEADER = "EventDateTime,DeviceMode,BolusType,Basal,CorrectionDelivered,TotalBolusInsulinDelivered,FoodDelivered,CarbSize,CGM"
    const val AZT1D_SUBJECT_14_HEADER = "EventDateTime,Basal,BolusType,CarbSize,CorrectionDelivered,FoodDelivered,Readings (CGM / BGM),TotalBolusInsulinDelivered,DeviceMode"
    const val METABONET_HEADER = "date,CGM,basal,bolus,insulin,carbs,insulin_delivery_modality,insulin_delivery_device"
    private const val LOOP_ID = "RecID|ParentLOOPDeviceUploadsID|PtID|UTCDtTm"

    /** 5-minute steps from local midnight on 2024-06-10. */
    fun clock(step: Int, separator: Char = ' ') =
        String.format(Locale.ROOT, "2024-06-%02d%c%02d:%02d:00", 10 + step / 288, separator, step % 288 / 12, step % 12 * 5)

    fun glucose(step: Int) = 120 + step * 7 % 40

    private fun isMeal(step: Int, extraMeal: Int?) = step % 96 == 50 || step == extraMeal

    fun azt1d(steps: Int, vararg extra: String, extraMeal: Int? = null, basal: (Int) -> String = { if (it % 288 < 144) "0.8" else "1.2" }): String =
        (listOf(AZT1D_HEADER) + (0 until steps).map { "${clock(it)},,,${basal(it)},,${if (isMeal(it, extraMeal)) "3.0,2.5,30" else ",,"},${glucose(it)}" } + extra).joinToString("\n")

    fun metaboNet(steps: Int, extraMeal: Int? = null, basal: (Int) -> String = { "0.1" }): String =
        (listOf(METABONET_HEADER) + (0 until steps).map { "${clock(it, 'T')},${glucose(it)},${basal(it)},${if (isMeal(it, extraMeal)) "3.0,3.1,30" else ",0.1,"},AID,Tandem" }).joinToString("\n")

    class LoopPerson(val id: String, val offset: String, val steps: Int, val extraMeal: Int? = null, val rate: (Int) -> String = { "1.5" })

    /** Rows of all [people] interleaved by blocks, as in the study's files, with CGM split over two of them. */
    fun writeLoop(root: File, people: List<LoopPerson>, cgmOnly: String? = null, extraBolus: List<String> = emptyList(), extraFood: List<String> = emptyList(), wizard: List<String> = emptyList()): File {
        val tables = File(root, "Data Tables").apply { mkdirs() }
        fun write(name: String, header: String, rows: List<String>) = File(tables, name).writeText((listOf(header) + rows).joinToString("\r\n", postfix = "\r\n"))
        fun interleaved(row: (LoopPerson, Int) -> String?) =
            (0..people.maxOf { it.steps } / 100).flatMap { block -> people.flatMap { p -> (block * 100 until minOf((block + 1) * 100, p.steps)).mapNotNull { row(p, it) } } }
        write("PtRoster.txt", "PtID|PtStatus|PtTimezoneOffset|AgeAtEnrollment", people.map { "${it.id}|Completed|${it.offset}|30" })
        val cgm = interleaved { p, i -> "$i|9|${p.id}|${clock(i)}|CGM|${glucose(i) / 18.01559}|mmol/L" } + listOfNotNull(cgmOnly?.let { "1|9|$it|${clock(0)}|CGM|6.0|mmol/L" })
        write("LOOPDeviceCGM1.txt", "$LOOP_ID|RecordType|CGMVal|Units", cgm.take(cgm.size / 2))
        write("LOOPDeviceCGM2.txt", "$LOOP_ID|RecordType|CGMVal|Units", cgm.drop(cgm.size / 2))
        write("LOOPDeviceBasal1.txt", "$LOOP_ID|BasalType|Duration|Rate|SuprBasalType|SuprRate", interleaved { p, i -> "$i|9|${p.id}|${clock(i)}|temp|300000|${p.rate(i)}|scheduled|1.0" })
        write(
            "LOOPDeviceBolus.txt", "$LOOP_ID|BolusType|Normal|ExpectedNormal|Extended|ExpectedExtended|Duration|ExpectedDuration",
            interleaved { p, i -> if (isMeal(i, p.extraMeal)) "$i|9|${p.id}|${clock(i)}|normal|3.0|||||" else null } + extraBolus
        )
        write("LOOPDeviceFood.txt", "$LOOP_ID|CarbsNet|CarbUnits", interleaved { p, i -> if (isMeal(i, p.extraMeal)) "$i|9|${p.id}|${clock(i)}|30|grams" else null } + extraFood)
        write("LOOPDeviceWizard.txt", "$LOOP_ID|CarbInput", wizard)
        return root
    }
}
