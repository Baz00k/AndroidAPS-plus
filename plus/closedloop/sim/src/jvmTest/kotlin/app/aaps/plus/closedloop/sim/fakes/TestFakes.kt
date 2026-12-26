package app.aaps.plus.closedloop.sim.fakes

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.data.time.SystemTimeZone
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Assertions.fail
import java.io.File
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

class FakeProfileUtil(
    override var units: GlucoseUnit = GlucoseUnit.MGDL
) : ProfileUtil {

    override val unitLabel: String
        get() = if (units == GlucoseUnit.MGDL) "mg/dL" else "mmol/L"

    override fun fromMgdlToStringWithUnits(valueInMgdl: Double?): String =
        valueInMgdl?.let {
            if (units == GlucoseUnit.MGDL) {
                "${it.roundToInt()} $unitLabel"
            } else {
                "${NumberFormat.DECIMAL_1.format(it * Constants.MGDL_TO_MMOLL)} $unitLabel"
            }
        } ?: ""

    override fun fromMgdlToUnits(valueInMgdl: Double, targetUnits: GlucoseUnit): Double =
        if (targetUnits == GlucoseUnit.MGDL) valueInMgdl else valueInMgdl * Constants.MGDL_TO_MMOLL

    override fun fromMmolToUnits(value: Double, targetUnits: GlucoseUnit): Double =
        if (targetUnits == GlucoseUnit.MMOL) value else value * Constants.MMOLL_TO_MGDL

    override fun valueInCurrentUnitsDetect(anyBg: Double): Double =
        if (isMmol(anyBg)) fromMmolToUnits(anyBg, units) else fromMgdlToUnits(anyBg, units)

    override fun stringInCurrentUnitsDetect(anyBg: Double): String =
        stringInUnitsDetect(anyBg, units)

    override fun fromMgdlToStringInUnits(valueInMgdl: Double?, targetUnits: GlucoseUnit): String {
        val v = valueInMgdl ?: return ""
        return if (targetUnits == GlucoseUnit.MGDL) {
            NumberFormat.INTEGER.format(v)
        } else {
            NumberFormat.DECIMAL_1.format(v * Constants.MGDL_TO_MMOLL)
        }
    }

    override fun fromMgdlToSignedStringInUnits(valueInMgdl: Double, targetUnits: GlucoseUnit): String {
        val prefix = if (valueInMgdl > 0) "+" else ""
        return prefix + fromMgdlToStringInUnits(valueInMgdl, targetUnits)
    }

    override fun isMgdl(anyBg: Double): Boolean = anyBg >= 36.0
    override fun isMmol(anyBg: Double): Boolean = anyBg < 36.0
    override fun unitsDetect(anyBg: Double): GlucoseUnit = if (isMgdl(anyBg)) GlucoseUnit.MGDL else GlucoseUnit.MMOL

    override fun valueInUnitsDetect(anyBg: Double, targetUnits: GlucoseUnit): Double =
        if (isMmol(anyBg)) fromMmolToUnits(anyBg, targetUnits) else fromMgdlToUnits(anyBg, targetUnits)

    override fun stringInUnitsDetect(anyBg: Double, targetUnits: GlucoseUnit): String {
        val mgdl = if (isMmol(anyBg)) anyBg * Constants.MMOLL_TO_MGDL else anyBg
        return fromMgdlToStringInUnits(mgdl, targetUnits)
    }

    override fun convertToMgdlDetect(anyBg: Double): Double =
        if (isMgdl(anyBg)) anyBg else anyBg * Constants.MMOLL_TO_MGDL

    override fun convertToMgdl(value: Double, sourceUnits: GlucoseUnit): Double =
        if (sourceUnits == GlucoseUnit.MGDL) value else value * Constants.MMOLL_TO_MGDL

    override fun convertToMmol(value: Double, sourceUnits: GlucoseUnit): Double =
        if (sourceUnits == GlucoseUnit.MGDL) value * Constants.MGDL_TO_MMOLL else value

    override fun toTargetRangeString(
        low: Double,
        high: Double,
        sourceUnits: GlucoseUnit,
        targetUnits: GlucoseUnit
    ): String {
        val lowMgdl = convertToMgdl(low, sourceUnits)
        val highMgdl = convertToMgdl(high, sourceUnits)
        return if (low == high) {
            fromMgdlToStringInUnits(lowMgdl, targetUnits)
        } else {
            "${fromMgdlToStringInUnits(lowMgdl, targetUnits)} - ${fromMgdlToStringInUnits(highMgdl, targetUnits)}"
        }
    }

    override fun getBasalProfilesDisplayable(profiles: Array<Profile.ProfileValue>, pumpType: PumpType): String =
        profiles.joinToString(", ") { "${it.timeAsSeconds / 3600}:00=${(it.value * 100).roundToInt() / 100.0}" }
}

class NoOpFabricPrivacy : FabricPrivacy {

    val exceptions = mutableListOf<Throwable>()

    override fun setUserProperty(key: String, value: String) = Unit
    override fun logCustom(event: String) = Unit
    override fun logCustom(name: String, params: Map<String, Long>) = Unit
    override fun logMessage(message: String) = Unit
    override fun logException(throwable: Throwable) {
        exceptions += throwable
    }

    override fun fabricEnabled(): Boolean = false
    override fun logWearException(wearException: EventData.WearException) = Unit
}

private val zoneLock = Any()

// Synchronized because TimeZone/Locale defaults are JVM-global; DetermineBasalSMB reads
// TimeZone.currentSystemDefault() for skip_neutral_temps and formats numbers via NumberFormat.
internal fun <T> inZone(zoneId: String, locale: Locale = Locale.US, block: () -> T): T =
    synchronized(zoneLock) {
        val oldZone = TimeZone.getDefault()
        val oldLocale = Locale.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zoneId))
        Locale.setDefault(locale)
        SystemTimeZone.invalidate()
        try {
            block()
        } finally {
            TimeZone.setDefault(oldZone)
            Locale.setDefault(oldLocale)
            SystemTimeZone.invalidate()
        }
    }

internal object SimTestPaths {

    fun resolveResDir(): File {
        System.getProperty("aaps.sim.resDir")?.let { prop ->
            val f = File(prop)
            if (f.isDirectory) return f
        }
        val candidates = listOf(
            File("src/jvmTest/res"),
            File("plus/closedloop/sim/src/jvmTest/res")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate plus/closedloop/sim/src/jvmTest/res from ${File(".").absolutePath}")
    }

    fun resolveFixturesDir(): File {
        System.getProperty("aaps.sim.fixturesDir")?.let { prop ->
            val f = File(prop)
            if (f.isDirectory) return f
        }
        val candidates = listOf(
            File("../../../app/src/androidTest/assets/results"),
            File("app/src/androidTest/assets/results")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/androidTest/assets/results from ${File(".").absolutePath}")
    }
}

internal object SimGolden {

    fun assertMatches(name: String, actual: String) {
        val file = File(SimTestPaths.resolveResDir(), "golden/$name")
        val text = actual.replace("\r\n", "\n")
        if (!file.exists()) {
            file.parentFile?.mkdirs()
            file.writeText(text)
            fail<Unit>("Golden file $name did not exist. It is written now from this run. Check it by hand and run the test again.")
        }
        assertWithMessage("golden file $name")
            .that(text)
            .isEqualTo(file.readText().replace("\r\n", "\n"))
    }
}
