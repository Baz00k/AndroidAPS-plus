package app.aaps.plus.closedloop

import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.RT
import app.aaps.database.Converters
import app.aaps.database.persistence.converters.fromDb
import app.aaps.database.persistence.converters.toDb
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test
import app.aaps.database.entities.APSResult as StoredResult

/** What the Loop reads from a result has to survive its clone, which it enacts, and its row in the database. */
internal class HovorkaMpcResultStorageTest : TestBaseWithProfile() {

    private data class Intent(val tempRequested: Boolean, val rate: Double, val duration: Int, val smb: Double, val stoppedEarly: Boolean)

    private fun APSResult.intent() = Intent(isTempBasalRequested, rate, duration, smb, stoppedEarly)

    private fun raw(rate: Double? = null, duration: Int? = null, units: Double? = null, eventualBG: Double? = 120.0) = RT(
        algorithm = APSResult.Algorithm.HOVORKA_MPC, runningDynamicIsf = false, timestamp = now, deliverAt = now,
        rate = rate, duration = duration, units = units, eventualBG = eventualBG, targetBG = 100.0, reason = StringBuilder("why")
    )

    // -1 and -1 are what a result holds when nobody asked for a temp basal.
    private val cases = mapOf(
        "no change" to (raw() to Intent(tempRequested = false, rate = -1.0, duration = -1, smb = 0.0, stoppedEarly = false)),
        "cancel" to (raw(rate = 0.0, duration = 0) to Intent(tempRequested = true, rate = 0.0, duration = 0, smb = 0.0, stoppedEarly = false)),
        "zero temp" to (raw(rate = 0.0, duration = 30) to Intent(tempRequested = true, rate = 0.0, duration = 30, smb = 0.0, stoppedEarly = false)),
        "set" to (raw(rate = 1.35, duration = 30) to Intent(tempRequested = true, rate = 1.35, duration = 30, smb = 0.0, stoppedEarly = false)),
        "set with SMB" to (raw(rate = 0.0, duration = 30, units = 0.45) to Intent(tempRequested = true, rate = 0.0, duration = 30, smb = 0.45, stoppedEarly = false)),
        "let run with SMB" to (raw(units = 0.45) to Intent(tempRequested = false, rate = -1.0, duration = -1, smb = 0.45, stoppedEarly = false)),
        "early stop" to (raw(eventualBG = null) to Intent(tempRequested = false, rate = -1.0, duration = -1, smb = 0.0, stoppedEarly = true)),
        "early stop that cancels" to (raw(rate = 0.0, duration = 0, eventualBG = null) to Intent(tempRequested = true, rate = 0.0, duration = 0, smb = 0.0, stoppedEarly = true))
    )

    /** Room keeps the algorithm as text. */
    private fun StoredResult.throughItsColumns(): StoredResult = with(Converters()) { copy(algorithm = toAlgorithm(fromAlgorithm(algorithm))!!) }

    private fun APSResult.throughTheDatabase(): APSResult = toDb().throughItsColumns().fromDb { apsResultProvider() }

    @Test
    fun `the clone keeps every intent`() {
        cases.forEach { (name, case) ->
            val (raw, expected) = case
            val clone = apsResultProvider().with(raw).newAndClone()
            assertWithMessage(name).that(clone.intent()).isEqualTo(expected)
            assertWithMessage(name).that(clone.algorithm).isEqualTo(APSResult.Algorithm.HOVORKA_MPC)
        }
    }

    @Test
    fun `the database keeps every intent`() {
        cases.forEach { (name, case) ->
            val (raw, expected) = case
            val read = apsResultProvider().with(raw).throughTheDatabase()
            assertWithMessage(name).that(read.intent()).isEqualTo(expected)
            assertWithMessage(name).that(read.rawData().toString()).isEqualTo(raw.toString())
            assertWithMessage("$name, cloned").that(read.newAndClone().intent()).isEqualTo(expected)
        }
    }

    @Test
    fun `the database keeps the inputs`() {
        val stored = apsResultProvider().with(raw(rate = 1.35, duration = 30)).also {
            it.glucoseStatus = GlucoseStatusSMB(glucose = 146.0, delta = -2.0, shortAvgDelta = -1.5, longAvgDelta = -1.0, date = now)
            it.currentTemp = CurrentTemp(duration = 12, rate = 0.8, minutesrunning = 18)
            it.iobData = arrayOf(IobTotal(now, iob = 1.2, activity = 0.01))
            it.mealData = MealData(carbs = 45.0, mealCOB = 31.0)
            it.autosensResult = AutosensResult(ratio = 1.1)
        }

        val read = stored.throughTheDatabase()

        assertThat(read.algorithm).isEqualTo(APSResult.Algorithm.HOVORKA_MPC)
        assertThat(read.date).isEqualTo(now)
        assertThat(read.glucoseStatus).isEqualTo(stored.glucoseStatus)
        assertThat(read.currentTemp).isEqualTo(stored.currentTemp)
        assertThat(read.iobData!!.map { it.iob to it.activity }).containsExactly(1.2 to 0.01)
        assertThat(read.mealData).isEqualTo(stored.mealData)
        assertThat(read.autosensResult!!.ratio).isEqualTo(1.1)
    }
}
