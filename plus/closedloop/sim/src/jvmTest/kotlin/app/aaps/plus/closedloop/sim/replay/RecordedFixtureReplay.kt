package app.aaps.plus.closedloop.sim.replay

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.datetime.parseIsoToEpochMillisOrNull
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusAutoIsf
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfile
import app.aaps.core.interfaces.aps.OapsProfileAutoIsf
import app.aaps.core.interfaces.aps.RT
import app.aaps.plugins.aps.openAPSAMA.DetermineBasalAMA
import app.aaps.plugins.aps.openAPSAutoISF.DetermineBasalAutoISF
import app.aaps.plugins.aps.openAPSSMB.DetermineBasalSMB
import app.aaps.plus.closedloop.sim.artifact.DivergenceHorizon
import app.aaps.plus.closedloop.sim.fakes.FakeProfileUtil
import app.aaps.plus.closedloop.sim.fakes.NoOpFabricPrivacy
import app.aaps.plus.closedloop.sim.fakes.SimTestPaths
import app.aaps.plus.closedloop.sim.fakes.inZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

data class RecordedFixture(
    val filename: String,
    val algorithm: String,
    val input: JsonObject,
    val expectedOutput: JsonObject
)

data class FixtureReplayOutcome(
    val filename: String,
    val algorithm: String,
    val actual: RT,
    val expected: JsonObject
)

object RecordedFixtureReplay {

    private val json = Json { ignoreUnknownKeys = true }

    fun loadAllFixtures(dir: File = SimTestPaths.resolveFixturesDir()): List<RecordedFixture> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedBy { it.name }
            ?.map { file ->
                val root = json.parseToJsonElement(file.readText()).jsonObject
                val algorithm = root.reqString("algorithm")
                val inputEl = root["input"] ?: error("Missing input in ${file.name}")
                val outputEl = root["output"] ?: error("Missing output in ${file.name}")
                val inputObj = if (inputEl is JsonPrimitive && inputEl.isString) {
                    json.parseToJsonElement(inputEl.content).jsonObject
                } else {
                    inputEl.jsonObject
                }
                val outputObj = if (outputEl is JsonPrimitive && outputEl.isString) {
                    json.parseToJsonElement(outputEl.content).jsonObject
                } else {
                    outputEl.jsonObject
                }
                RecordedFixture(
                    filename = file.name,
                    algorithm = algorithm,
                    input = inputObj,
                    expectedOutput = outputObj
                )
            }
            ?: emptyList()

    fun replay(fixture: RecordedFixture, zoneId: String = "UTC"): FixtureReplayOutcome {
        val input = fixture.input
        val profileObj = input.reqObj("profile")
        val outUnits = profileObj.optString("out_units") ?: "mg/dL"
        val profileUtil = FakeProfileUtil(
            if (outUnits.equals("mmol/L", ignoreCase = true)) GlucoseUnit.MMOL else GlucoseUnit.MGDL
        )
        val fabricPrivacy = NoOpFabricPrivacy()

        return inZone(zoneId, Locale.US) {
            when (fixture.algorithm) {
                "OpenAPSSMBPlugin" -> {
                    val rt = replaySmb(input, dynIsfMode = false, profileUtil, fabricPrivacy)
                    FixtureReplayOutcome(fixture.filename, fixture.algorithm, rt, fixture.expectedOutput)
                }
                "OpenAPSSMBDynamicISFPlugin" -> {
                    val rt = replaySmb(input, dynIsfMode = true, profileUtil, fabricPrivacy)
                    FixtureReplayOutcome(fixture.filename, fixture.algorithm, rt, fixture.expectedOutput)
                }
                "OpenAPSAMAPlugin" -> {
                    val rt = replayAma(input, profileUtil)
                    FixtureReplayOutcome(fixture.filename, fixture.algorithm, rt, fixture.expectedOutput)
                }
                "OpenAPSSMBAutoISFPlugin" -> {
                    val rt = replayAutoIsf(input, profileUtil)
                    FixtureReplayOutcome(fixture.filename, fixture.algorithm, rt, fixture.expectedOutput)
                }
                else -> error("Unsupported algorithm '${fixture.algorithm}' in ${fixture.filename}")
            }
        }
    }

    fun computeDivergenceHorizon(outcomes: List<FixtureReplayOutcome>): DivergenceHorizon {
        var matching = 0
        for ((index, outcome) in outcomes.withIndex()) {
            val diff = firstFieldDifference(outcome)
            if (diff != null) {
                return DivergenceHorizon(
                    totalCycles = outcomes.size,
                    matchingCycles = matching,
                    firstDivergentCycleIndex = index,
                    firstDivergentTimeMs = outcome.actual.timestamp,
                    field = diff.first,
                    expected = diff.second,
                    actual = diff.third
                )
            }
            matching += 1
        }
        return DivergenceHorizon(
            totalCycles = outcomes.size,
            matchingCycles = matching
        )
    }

    fun firstFieldDifference(outcome: FixtureReplayOutcome): Triple<String, String, String>? {
        val actual = outcome.actual
        val expected = outcome.expected
        val isAutoIsf = outcome.algorithm == "OpenAPSSMBAutoISFPlugin"

        val expectedTick = expected["tick"]?.jsonPrimitive?.content ?: ""
        val actualTick = actual.tick ?: ""
        if (actualTick != expectedTick) {
            return Triple("tick", expectedTick, actualTick)
        }

        val expectedEventual = expected.optDouble("eventualBG")
        if (isAutoIsf) {
            if ((actual.eventualBG == null) != (expectedEventual == null)) {
                return Triple("eventualBG", expectedEventual.toString(), actual.eventualBG.toString())
            }
            if (actual.eventualBG != null && expectedEventual != null && abs(actual.eventualBG!! - expectedEventual) > 1.0) {
                return Triple("eventualBG", expectedEventual.toString(), actual.eventualBG.toString())
            }
        } else {
            checkDouble("eventualBG", actual.eventualBG, expectedEventual)?.let { return it }
        }

        checkDouble("targetBG", actual.targetBG, expected.optDouble("targetBG"))?.let { return it }
        checkDouble("snoozeBG", actual.snoozeBG, expected.optDouble("snoozeBG"))?.let { return it }
        checkDouble("insulinReq", actual.insulinReq, expected.optDouble("insulinReq"))?.let { return it }
        checkExactNullableInt("carbsReq", actual.carbsReq, expected.optInt("carbsReq"))?.let { return it }
        checkExactNullableInt("carbsReqWithin", actual.carbsReqWithin, expected.optInt("carbsReqWithin"))?.let { return it }
        checkDouble("units", actual.units, expected.optDouble("units"))?.let { return it }
        checkDouble("sensitivityRatio", actual.sensitivityRatio, expected.optDouble("sensitivityRatio"))?.let { return it }
        checkExactNullableInt("duration", actual.duration, expected.optInt("duration"))?.let { return it }
        checkDouble("rate", actual.rate, expected.optDouble("rate"))?.let { return it }
        checkDouble("COB", actual.COB, expected.optDouble("COB"))?.let { return it }
        checkDouble("IOB", actual.IOB, expected.optDouble("IOB"))?.let { return it }

        val expectedVarSens = expected.optDouble("variable_sens")
        if (expectedVarSens != null) {
            checkDouble("variable_sens", actual.variable_sens, expectedVarSens)?.let { return it }
        }

        // Upstream Kotlin DetermineBasalAMA trims/rounds predBGs.IOB differently from the recorded JS AMA
        // outputs (ReplayApsResultsTest.kt:565-577 also excludes AMA predBGs); check all 82 SMB/DynISF/AutoISF curves.
        if (outcome.algorithm != "OpenAPSAMAPlugin") {
            expected["predBGs"]?.jsonObject?.let { expPred ->
                val actPred = actual.predBGs
                val predTol = if (isAutoIsf) 1 else 0
                checkPredCurve("predBGs.IOB", actPred?.IOB, expPred.optIntList("IOB"), predTol)?.let { return it }
                checkPredCurve("predBGs.ZT", actPred?.ZT, expPred.optIntList("ZT"), predTol)?.let { return it }
                checkPredCurve("predBGs.UAM", actPred?.UAM, expPred.optIntList("UAM"), predTol)?.let { return it }
                checkPredCurve("predBGs.COB", actPred?.COB, expPred.optIntList("COB"), predTol)?.let { return it }
                checkPredCurve("predBGs.aCOB", actPred?.aCOB, expPred.optIntList("aCOB"), predTol)?.let { return it }
            }
        }

        return null
    }

    private fun checkPredCurve(
        field: String,
        actual: List<Int>?,
        expected: List<Int>?,
        tolerance: Int
    ): Triple<String, String, String>? {
        if (expected == null) return null
        if (actual == null) return Triple(field, "size=${expected.size}", "null")
        if (actual.size != expected.size) {
            return Triple(field, "size=${expected.size}", "size=${actual.size}")
        }
        for (i in expected.indices) {
            if (abs(actual[i] - expected[i]) > tolerance) {
                return Triple("$field[$i]", expected[i].toString(), actual[i].toString())
            }
        }
        return null
    }

    private fun replaySmb(
        input: JsonObject,
        dynIsfMode: Boolean,
        profileUtil: FakeProfileUtil,
        fabricPrivacy: NoOpFabricPrivacy
    ): RT {
        val gsObj = input.reqObj("glucoseStatus")
        val ctObj = input.reqObj("currenttemp")
        val asObj = input.reqObj("autosens_data")
        val pObj = input.reqObj("profile")
        val mObj = input.reqObj("meal_data")

        val glucoseStatus = GlucoseStatusSMB(
            glucose = gsObj.reqDouble("glucose"),
            noise = gsObj.reqDouble("noise"),
            delta = gsObj.reqDouble("delta"),
            shortAvgDelta = gsObj.reqDouble("short_avgdelta"),
            longAvgDelta = gsObj.reqDouble("long_avgdelta"),
            date = gsObj.reqLong("date")
        )
        val currentTemp = CurrentTemp(
            duration = ctObj.reqInt("duration"),
            rate = ctObj.reqDouble("rate"),
            minutesrunning = ctObj.optInt("minutesrunning")
        )
        val autosens = AutosensResult(ratio = asObj.reqDouble("ratio"))
        val iobArray = input.reqArray("iob_data").toIobArray()
        val profile = OapsProfile(
            dia = 0.0,
            min_5m_carbimpact = 0.0,
            max_iob = pObj.reqDouble("max_iob"),
            max_daily_basal = pObj.reqDouble("max_daily_basal"),
            max_basal = pObj.reqDouble("max_basal"),
            min_bg = pObj.reqDouble("min_bg"),
            max_bg = pObj.reqDouble("max_bg"),
            target_bg = pObj.reqDouble("target_bg"),
            carb_ratio = pObj.reqDouble("carb_ratio"),
            sens = pObj.reqDouble("sens"),
            autosens_adjust_targets = false,
            max_daily_safety_multiplier = pObj.reqDouble("max_daily_safety_multiplier"),
            current_basal_safety_multiplier = pObj.reqDouble("current_basal_safety_multiplier"),
            lgsThreshold = if (dynIsfMode) pObj.optInt("lgsThreshold") else null,
            high_temptarget_raises_sensitivity = pObj.reqBool("high_temptarget_raises_sensitivity"),
            low_temptarget_lowers_sensitivity = pObj.reqBool("low_temptarget_lowers_sensitivity"),
            sensitivity_raises_target = pObj.reqBool("sensitivity_raises_target"),
            resistance_lowers_target = pObj.reqBool("resistance_lowers_target"),
            adv_target_adjustments = pObj.reqBool("adv_target_adjustments"),
            exercise_mode = pObj.reqBool("exercise_mode"),
            half_basal_exercise_target = pObj.reqInt("half_basal_exercise_target"),
            maxCOB = pObj.reqInt("maxCOB"),
            skip_neutral_temps = pObj.reqBool("skip_neutral_temps"),
            remainingCarbsCap = pObj.reqInt("remainingCarbsCap"),
            enableUAM = pObj.reqBool("enableUAM"),
            A52_risk_enable = pObj.reqBool("A52_risk_enable"),
            SMBInterval = pObj.reqInt("SMBInterval"),
            enableSMB_with_COB = pObj.reqBool("enableSMB_with_COB"),
            enableSMB_with_temptarget = pObj.reqBool("enableSMB_with_temptarget"),
            allowSMB_with_high_temptarget = pObj.reqBool("allowSMB_with_high_temptarget"),
            enableSMB_always = pObj.reqBool("enableSMB_always"),
            enableSMB_after_carbs = pObj.reqBool("enableSMB_after_carbs"),
            maxSMBBasalMinutes = pObj.reqInt("maxSMBBasalMinutes"),
            maxUAMSMBBasalMinutes = pObj.reqInt("maxUAMSMBBasalMinutes"),
            bolus_increment = pObj.reqDouble("bolus_increment"),
            carbsReqThreshold = pObj.reqInt("carbsReqThreshold"),
            current_basal = pObj.reqDouble("current_basal"),
            temptargetSet = pObj.reqBool("temptargetSet"),
            autosens_max = pObj.reqDouble("autosens_max"),
            out_units = pObj.optString("out_units") ?: "mg/dL",
            variable_sens = if (dynIsfMode) pObj.reqDouble("variable_sens") else 0.0,
            insulinDivisor = if (dynIsfMode) pObj.reqInt("insulinDivisor") else 0,
            TDD = if (dynIsfMode) pObj.reqDouble("TDD") else 0.0
        )
        val mealData = MealData(
            carbs = mObj.reqDouble("carbs"),
            mealCOB = mObj.reqDouble("mealCOB"),
            slopeFromMaxDeviation = mObj.reqDouble("slopeFromMaxDeviation"),
            slopeFromMinDeviation = mObj.reqDouble("slopeFromMinDeviation"),
            lastBolusTime = mObj.reqLong("lastBolusTime"),
            lastCarbTime = mObj.reqLong("lastCarbTime")
        )

        return DetermineBasalSMB(profileUtil, fabricPrivacy).determine_basal(
            glucose_status = glucoseStatus,
            currenttemp = currentTemp,
            iob_data_array = iobArray,
            profile = profile,
            autosens_data = autosens,
            meal_data = mealData,
            microBolusAllowed = input.reqBool("microBolusAllowed"),
            currentTime = input.reqLong("currentTime"),
            flatBGsDetected = input.reqBool("flatBGsDetected"),
            dynIsfMode = dynIsfMode
        )
    }

    private fun replayAma(input: JsonObject, profileUtil: FakeProfileUtil): RT {
        val gsObj = input.reqObj("glucoseStatus")
        val ctObj = input.reqObj("currenttemp")
        val asObj = input.reqObj("autosens_data")
        val pObj = input.reqObj("profile")
        val mObj = input.reqObj("meal_data")

        val glucoseStatus = GlucoseStatusSMB(
            glucose = gsObj.reqDouble("glucose"),
            noise = 0.0,
            delta = gsObj.reqDouble("delta"),
            shortAvgDelta = gsObj.reqDouble("short_avgdelta"),
            longAvgDelta = gsObj.reqDouble("long_avgdelta"),
            date = 0L
        )
        val currentTemp = CurrentTemp(
            duration = ctObj.reqInt("duration"),
            rate = ctObj.reqDouble("rate"),
            minutesrunning = ctObj.optInt("minutesrunning")
        )
        val autosens = AutosensResult(ratio = asObj.reqDouble("ratio"))
        val iobArray = input.reqArray("iob_data").toIobArray()
        val profile = OapsProfile(
            dia = pObj.reqDouble("dia"),
            min_5m_carbimpact = pObj.reqDouble("min_5m_carbimpact"),
            max_iob = pObj.reqDouble("max_iob"),
            max_daily_basal = pObj.reqDouble("max_daily_basal"),
            max_basal = pObj.reqDouble("max_basal"),
            min_bg = pObj.reqDouble("min_bg"),
            max_bg = pObj.reqDouble("max_bg"),
            target_bg = pObj.reqDouble("target_bg"),
            carb_ratio = pObj.reqDouble("carb_ratio"),
            sens = pObj.reqDouble("sens"),
            autosens_adjust_targets = pObj.reqBool("autosens_adjust_targets"),
            max_daily_safety_multiplier = pObj.reqDouble("max_daily_safety_multiplier"),
            current_basal_safety_multiplier = pObj.reqDouble("current_basal_safety_multiplier"),
            lgsThreshold = 0,
            high_temptarget_raises_sensitivity = false,
            low_temptarget_lowers_sensitivity = false,
            sensitivity_raises_target = false,
            resistance_lowers_target = false,
            adv_target_adjustments = false,
            exercise_mode = false,
            half_basal_exercise_target = 0,
            maxCOB = 0,
            skip_neutral_temps = pObj.reqBool("skip_neutral_temps"),
            remainingCarbsCap = 0,
            enableUAM = false,
            A52_risk_enable = false,
            SMBInterval = 0,
            enableSMB_with_COB = false,
            enableSMB_with_temptarget = false,
            allowSMB_with_high_temptarget = false,
            enableSMB_always = false,
            enableSMB_after_carbs = false,
            maxSMBBasalMinutes = 0,
            maxUAMSMBBasalMinutes = 0,
            bolus_increment = 0.0,
            carbsReqThreshold = 0,
            current_basal = pObj.reqDouble("current_basal"),
            temptargetSet = pObj.reqBool("temptargetSet"),
            autosens_max = 0.0,
            out_units = pObj.optString("out_units") ?: "mg/dL",
            variable_sens = 0.0,
            insulinDivisor = 0,
            TDD = 0.0
        )
        val mealData = MealData(
            carbs = mObj.reqDouble("carbs"),
            mealCOB = mObj.reqDouble("mealCOB"),
            slopeFromMaxDeviation = 0.0,
            slopeFromMinDeviation = 0.0,
            lastBolusTime = 0L,
            lastCarbTime = 0L
        )

        return DetermineBasalAMA(profileUtil).determine_basal(
            glucose_status = glucoseStatus,
            currenttemp = currentTemp,
            iob_data_array = iobArray,
            profile = profile,
            autosens_data = autosens,
            meal_data = mealData,
            currentTime = 0L
        )
    }

    private fun replayAutoIsf(input: JsonObject, profileUtil: FakeProfileUtil): RT {
        val gsObj = input.reqObj("glucoseStatus")
        val ctObj = input.reqObj("currenttemp")
        val asObj = input.reqObj("autosens_data")
        val pObj = input.reqObj("profile")
        val mObj = input.reqObj("meal_data")

        val glucoseStatus = GlucoseStatusAutoIsf(
            glucose = gsObj.reqDouble("glucose"),
            noise = gsObj.reqDouble("noise"),
            delta = gsObj.reqDouble("delta"),
            shortAvgDelta = gsObj.reqDouble("short_avgdelta"),
            longAvgDelta = gsObj.reqDouble("long_avgdelta"),
            date = gsObj.reqLong("date"),
            duraISFminutes = gsObj.reqDouble("dura_ISF_minutes"),
            duraISFaverage = gsObj.reqDouble("dura_ISF_average"),
            parabolaMinutes = gsObj.optDouble("parabola_fit_minutes") ?: 0.0,
            a0 = gsObj.reqDouble("parabola_fit_a0"),
            a1 = gsObj.reqDouble("parabola_fit_a1"),
            a2 = gsObj.reqDouble("parabola_fit_a2"),
            bgAcceleration = gsObj.reqDouble("bg_acceleration"),
            corrSqu = gsObj.reqDouble("parabola_fit_correlation")
        )
        val currentTemp = CurrentTemp(
            duration = ctObj.reqInt("duration"),
            rate = ctObj.reqDouble("rate"),
            minutesrunning = ctObj.optInt("minutesrunning")
        )
        val autosens = AutosensResult(ratio = asObj.reqDouble("ratio"))
        val iobArray = input.reqArray("iob_data").toIobArray()

        val initialProfile = OapsProfileAutoIsf(
            dia = 0.0,
            min_5m_carbimpact = 0.0,
            max_iob = pObj.reqDouble("max_iob"),
            max_daily_basal = pObj.reqDouble("max_daily_basal"),
            max_basal = pObj.reqDouble("max_basal"),
            min_bg = pObj.reqDouble("min_bg"),
            max_bg = pObj.reqDouble("max_bg"),
            target_bg = pObj.reqDouble("target_bg"),
            carb_ratio = pObj.reqDouble("carb_ratio"),
            sens = pObj.reqDouble("sens"),
            autosens_adjust_targets = false,
            max_daily_safety_multiplier = pObj.reqDouble("max_daily_safety_multiplier"),
            current_basal_safety_multiplier = pObj.reqDouble("current_basal_safety_multiplier"),
            lgsThreshold = null,
            high_temptarget_raises_sensitivity = pObj.reqBool("high_temptarget_raises_sensitivity"),
            low_temptarget_lowers_sensitivity = pObj.reqBool("low_temptarget_lowers_sensitivity"),
            sensitivity_raises_target = pObj.reqBool("sensitivity_raises_target"),
            resistance_lowers_target = pObj.reqBool("resistance_lowers_target"),
            adv_target_adjustments = pObj.reqBool("adv_target_adjustments"),
            exercise_mode = pObj.reqBool("exercise_mode"),
            half_basal_exercise_target = pObj.reqInt("half_basal_exercise_target"),
            maxCOB = pObj.reqInt("maxCOB"),
            skip_neutral_temps = pObj.reqBool("skip_neutral_temps"),
            remainingCarbsCap = pObj.reqInt("remainingCarbsCap"),
            enableUAM = pObj.reqBool("enableUAM"),
            A52_risk_enable = pObj.reqBool("A52_risk_enable"),
            SMBInterval = pObj.reqInt("SMBInterval"),
            enableSMB_with_COB = pObj.reqBool("enableSMB_with_COB"),
            enableSMB_with_temptarget = pObj.reqBool("enableSMB_with_temptarget"),
            allowSMB_with_high_temptarget = pObj.reqBool("allowSMB_with_high_temptarget"),
            enableSMB_always = pObj.reqBool("enableSMB_always"),
            enableSMB_after_carbs = pObj.reqBool("enableSMB_after_carbs"),
            maxSMBBasalMinutes = pObj.reqInt("maxSMBBasalMinutes"),
            maxUAMSMBBasalMinutes = pObj.reqInt("maxUAMSMBBasalMinutes"),
            bolus_increment = pObj.reqDouble("bolus_increment"),
            carbsReqThreshold = pObj.reqInt("carbsReqThreshold"),
            current_basal = pObj.reqDouble("current_basal"),
            temptargetSet = pObj.reqBool("temptargetSet"),
            autosens_max = pObj.reqDouble("autosens_max"),
            out_units = pObj.optString("out_units") ?: "mg/dL",
            variable_sens = 0.0,
            autoISF_version = pObj.optString("autoISF_version") ?: "",
            enable_autoISF = pObj.reqBool("enable_autoISF"),
            autoISF_max = pObj.reqDouble("autoISF_max"),
            autoISF_min = pObj.reqDouble("autoISF_min"),
            bgAccel_ISF_weight = pObj.reqDouble("bgAccel_ISF_weight"),
            bgBrake_ISF_weight = pObj.reqDouble("bgBrake_ISF_weight"),
            pp_ISF_weight = pObj.reqDouble("pp_ISF_weight"),
            lower_ISFrange_weight = pObj.reqDouble("lower_ISFrange_weight"),
            higher_ISFrange_weight = pObj.reqDouble("higher_ISFrange_weight"),
            dura_ISF_weight = pObj.reqDouble("dura_ISF_weight"),
            smb_delivery_ratio = pObj.reqDouble("smb_delivery_ratio"),
            smb_delivery_ratio_min = pObj.reqDouble("smb_delivery_ratio_min"),
            smb_delivery_ratio_max = pObj.reqDouble("smb_delivery_ratio_max"),
            smb_delivery_ratio_bg_range = pObj.reqDouble("smb_delivery_ratio_bg_range"),
            smb_max_range_extension = pObj.reqDouble("smb_max_range_extension"),
            enableSMB_EvenOn_OddOff_always = pObj.reqBool("enableSMB_EvenOn_OddOff_always"),
            iob_threshold_percent = pObj.reqInt("iob_threshold_percent"),
            profile_percentage = pObj.reqInt("profile_percentage")
        )

        val variableSens = computeAutoIsfVariableSens(initialProfile, glucoseStatus, autosens.ratio)
        val profile = initialProfile.copy(variable_sens = variableSens)

        val mealData = MealData(
            carbs = mObj.reqDouble("carbs"),
            mealCOB = mObj.reqDouble("mealCOB"),
            slopeFromMaxDeviation = mObj.reqDouble("slopeFromMaxDeviation"),
            slopeFromMinDeviation = mObj.reqDouble("slopeFromMinDeviation"),
            lastBolusTime = mObj.reqLong("lastBolusTime"),
            lastCarbTime = mObj.reqLong("lastCarbTime")
        )

        val microBolusAllowed = input.reqBool("microBolusAllowed")
        val targetBg = (profile.min_bg + profile.max_bg) / 2.0
        val loopWantedSmb = computeAutoIsfLoopSmb(microBolusAllowed, profile, iobArray[0].iob, targetBg)
        val smbRatio = computeAutoIsfSmbRatio(glucoseStatus.glucose.toInt(), targetBg, profile, loopWantedSmb)

        return DetermineBasalAutoISF(profileUtil).determine_basal(
            glucose_status = glucoseStatus,
            currenttemp = currentTemp,
            iob_data_array = iobArray,
            profile = profile,
            autosens_data = autosens,
            meal_data = mealData,
            microBolusAllowed = microBolusAllowed,
            currentTime = input.reqLong("currentTime"),
            flatBGsDetected = input.reqBool("flatBGsDetected"),
            autoIsfMode = true,
            iob_threshold_percent = profile.iob_threshold_percent,
            smb_max_range_extension = profile.smb_max_range_extension,
            profile_percentage = profile.profile_percentage,
            smb_ratio = smbRatio,
            loop_wanted_smb = loopWantedSmb,
            auto_isf_consoleLog = mutableListOf("end AutoISF"),
            auto_isf_consoleError = mutableListOf("start AutoISF")
        )
    }

    internal fun computeAutoIsfVariableSens(
        profile: OapsProfileAutoIsf,
        gs: GlucoseStatusAutoIsf,
        autosensRatio: Double
    ): Double {
        val sens = profile.sens
        val targetBg = (profile.min_bg + profile.max_bg) / 2.0
        val normalTarget = Constants.NORMAL_TARGET_MGDL.toDouble()
        val highTtrs = profile.exercise_mode || profile.high_temptarget_raises_sensitivity

        val sensitivityRatio = if (
            (highTtrs && profile.temptargetSet && Constants.isAboveNormalTarget(targetBg)) ||
            (profile.low_temptarget_lowers_sensitivity && profile.temptargetSet && Constants.isBelowNormalTarget(targetBg))
        ) {
            val c = profile.half_basal_exercise_target - normalTarget
            if (c * (c + targetBg - normalTarget) <= 0.0) {
                profile.autosens_max
            } else {
                roundDigits(min(c / (c + targetBg - normalTarget), profile.autosens_max), 2)
            }
        } else {
            autosensRatio
        }

        if (!profile.enable_autoISF) {
            return roundDigits(sens / sensitivityRatio, 1)
        }

        val dura05 = gs.duraISFminutes
        val avg05 = gs.duraISFaverage
        val bgOff = targetBg + 10.0 - gs.glucose
        val fitCorr = gs.corrSqu
        val bgAcce = gs.bgAcceleration
        var acceWeight = 1.0
        var acceIsf = 1.0
        var sensModified = false

        if (gs.a2 != 0.0 && fitCorr >= 0.9) {
            var minmaxDelta = -gs.a1 / 2.0 / gs.a2 * 5.0
            val minmaxValue = roundDigits(gs.a0 - minmaxDelta * minmaxDelta / 25.0 * gs.a2, 1)
            minmaxDelta = roundDigits(minmaxDelta, 1)
            if (minmaxDelta > 0.0 && bgAcce > 0.0 && minmaxDelta <= 30.0 && minmaxValue < targetBg) {
                acceWeight = -profile.bgBrake_ISF_weight
            }
        }

        if (fitCorr >= 0.9) {
            val fitShare = 10.0 * (fitCorr - 0.9)
            var capWeight = 1.0
            if (acceWeight == 1.0 && gs.glucose < targetBg) {
                if (bgAcce > 0.0) {
                    if (bgAcce > 1.0) capWeight = 0.5
                    acceWeight = profile.bgBrake_ISF_weight
                } else if (bgAcce < 0.0) {
                    acceWeight = profile.bgAccel_ISF_weight
                }
            } else if (acceWeight == 1.0) {
                if (bgAcce < 0.0) {
                    acceWeight = profile.bgBrake_ISF_weight
                } else if (bgAcce > 0.0) {
                    acceWeight = profile.bgAccel_ISF_weight
                }
            }
            acceIsf = 1.0 + bgAcce * capWeight * acceWeight * fitShare
            if (acceIsf != 1.0) sensModified = true
        }

        val bgIsf = 1.0 + interpolateAutoIsf(100.0 - bgOff, profile.lower_ISFrange_weight, profile.higher_ISFrange_weight)
        if (bgIsf < 1.0) {
            var liftIsf = min(bgIsf, acceIsf)
            if (acceIsf > 1.0) liftIsf = bgIsf * acceIsf
            val finalIsf = withinAutoIsfLimits(
                liftIsf,
                profile.autoISF_min,
                profile.autoISF_max,
                sensitivityRatio,
                profile.temptargetSet,
                highTtrs,
                targetBg
            )
            return min(720.0, roundDigits(sens / finalIsf, 1))
        } else if (bgIsf > 1.0) {
            sensModified = true
        }

        var ppIsf = 1.0
        if (!(bgOff > 0.0) && !(gs.shortAvgDelta < 0.0)) {
            ppIsf = 1.0 + max(0.0, gs.delta * profile.pp_ISF_weight)
            if (ppIsf != 1.0) sensModified = true
        }

        var duraIsf = 1.0
        if (dura05 >= 10.0 && avg05 > targetBg) {
            duraIsf += (dura05 / 60.0) * (profile.dura_ISF_weight / targetBg) * (avg05 - targetBg)
            sensModified = true
        }

        if (sensModified) {
            var liftIsf = max(duraIsf, max(bgIsf, max(acceIsf, ppIsf)))
            if (acceIsf < 1.0) liftIsf *= acceIsf
            val finalIsf = withinAutoIsfLimits(
                liftIsf,
                profile.autoISF_min,
                profile.autoISF_max,
                sensitivityRatio,
                profile.temptargetSet,
                highTtrs,
                targetBg
            )
            return roundDigits(sens / finalIsf, 1)
        }
        return roundDigits(sens / sensitivityRatio, 1)
    }

    private fun interpolateAutoIsf(xdata: Double, lowerWeight: Double, higherWeight: Double): Double {
        val polyX = doubleArrayOf(50.0, 60.0, 80.0, 90.0, 100.0, 110.0, 150.0, 180.0, 200.0)
        val polyY = doubleArrayOf(-0.5, -0.5, -0.3, -0.2, 0.0, 0.0, 0.5, 0.7, 0.7)
        val polyMax = polyX.lastIndex
        var newVal = 1.0
        if (polyX[0] > xdata) {
            newVal = polyY[0] + (polyY[1] - polyY[0]) / (polyX[1] - polyX[0]) * (xdata - polyX[0])
        } else if (polyX[polyMax] < xdata) {
            newVal = polyY[polyMax - 1] + (polyY[polyMax] - polyY[polyMax - 1]) / (polyX[polyMax] - polyX[polyMax - 1]) * (xdata - polyX[polyMax - 1])
        } else {
            var lowVal = 1.0
            var lowX = polyX[0]
            for (i in 0..polyMax) {
                val step = polyX[i]
                val sVal = polyY[i]
                if (step == xdata) {
                    newVal = sVal
                    break
                } else if (step > xdata) {
                    newVal = lowVal + (sVal - lowVal) / (step - lowX) * (xdata - lowX)
                    break
                }
                lowVal = sVal
                lowX = step
            }
        }
        return if (xdata > 100.0) newVal * higherWeight else newVal * lowerWeight
    }

    private fun withinAutoIsfLimits(
        liftIsf: Double,
        minReduction: Double,
        maxReduction: Double,
        sensitivityRatio: Double,
        temptargetSet: Boolean,
        highTtrs: Boolean,
        targetBg: Double
    ): Double {
        val limited = liftIsf.coerceIn(minReduction, maxReduction)
        return when {
            highTtrs && temptargetSet && Constants.isAboveNormalTarget(targetBg) -> limited * sensitivityRatio
            limited >= 1.0 -> max(limited, sensitivityRatio)
            else -> min(limited, sensitivityRatio)
        }
    }

    private fun computeAutoIsfLoopSmb(
        microBolusAllowed: Boolean,
        profile: OapsProfileAutoIsf,
        iobNow: Double,
        targetBg: Double
    ): String {
        if (!microBolusAllowed) return "AAPS"
        if (!profile.enableSMB_EvenOn_OddOff_always) return "AAPS"
        val useIobTh = profile.iob_threshold_percent != 100
        val reductionRatio = if (useIobTh) profile.profile_percentage / 100.0 else 1.0
        val iobThEffective = profile.iob_threshold_percent / 100.0 * profile.max_iob * reductionRatio
        val evenTarget = if (profile.out_units == "mmol/L") {
            val target = targetBg * Constants.MGDL_TO_MMOLL
            roundDigits(target * 10.0, 0).toInt() % 2 == 0
        } else {
            roundDigits(targetBg, 0).toInt() % 2 == 0
        }
        return when {
            !evenTarget -> "blocked"
            profile.max_iob == 0.0 -> "blocked"
            useIobTh && iobThEffective < iobNow -> "iobTH"
            profile.target_bg < 100.0 -> "fullLoop"
            else -> "enforced"
        }
    }

    private fun computeAutoIsfSmbRatio(
        bg: Int,
        targetBg: Double,
        profile: OapsProfileAutoIsf,
        loopWantedSmb: String
    ): Double {
        val fixSmb = profile.smb_delivery_ratio
        val lower = min(profile.smb_delivery_ratio_min, profile.smb_delivery_ratio_max)
        val higher = max(profile.smb_delivery_ratio_min, profile.smb_delivery_ratio_max)
        val bgRange = if (profile.out_units == "mmol/L" && profile.smb_delivery_ratio_bg_range < 20.0) {
            profile.smb_delivery_ratio_bg_range * Constants.MMOLL_TO_MGDL
        } else {
            profile.smb_delivery_ratio_bg_range
        }
        var interpolated = fixSmb
        if (bgRange > 0.0) {
            interpolated = (lower + (higher - lower) * (bg - targetBg) / bgRange).coerceIn(lower, higher)
        }
        if (loopWantedSmb == "fullLoop") return max(fixSmb, interpolated)
        if (bgRange == 0.0) return fixSmb
        if (bg <= targetBg) return lower
        if (bg >= targetBg + bgRange) return higher
        return interpolated
    }

    private fun roundDigits(value: Double, digits: Int): Double {
        if (!value.isFinite()) return value
        val scale = 10.0.pow(digits.toDouble())
        return (value * scale).roundToLong() / scale
    }

    private fun JsonArray.toIobArray(): Array<IobTotal> =
        Array(size) { i -> this[i].jsonObject.toIob() }

    private fun JsonObject.toIob(): IobTotal =
        IobTotal(
            time = parseIsoToEpochMillisOrNull(reqString("time"))
                ?: error("Invalid ISO time in iob_data: ${this["time"]}"),
            iob = reqDouble("iob"),
            basaliob = reqDouble("basaliob"),
            bolussnooze = reqDouble("bolussnooze"),
            activity = reqDouble("activity"),
            lastBolusTime = reqLong("lastBolusTime"),
            iobWithZeroTemp = this["iobWithZeroTemp"]?.jsonObject?.toIob()
        )

    private fun checkDouble(field: String, actual: Double?, expected: Double?): Triple<String, String, String>? =
        if (!sameNullableDouble(actual, expected)) Triple(field, expected.toString(), actual.toString()) else null

    private fun checkExactNullableInt(field: String, actual: Int?, expected: Int?): Triple<String, String, String>? =
        if (actual != expected) Triple(field, expected.toString(), actual.toString()) else null

    private fun sameNullableDouble(actual: Double?, expected: Double?): Boolean {
        if (actual == null && expected == null) return true
        if (actual == null || expected == null) return false
        return abs(actual - expected) <= 1e-9
    }

    private fun JsonObject.reqObj(key: String): JsonObject =
        this[key]?.jsonObject ?: error("Missing object key '$key'")

    private fun JsonObject.reqArray(key: String): JsonArray =
        this[key]?.jsonArray ?: error("Missing array key '$key'")

    private fun JsonObject.reqString(key: String): String =
        this[key]?.jsonPrimitive?.content ?: error("Missing string key '$key'")

    private fun JsonObject.optString(key: String): String? =
        this[key]?.jsonPrimitive?.content

    private fun JsonObject.reqDouble(key: String): Double =
        this[key]?.jsonPrimitive?.double ?: error("Missing double key '$key'")

    private fun JsonObject.optDouble(key: String): Double? =
        this[key]?.let { el -> if (el is JsonPrimitive && el.content != "null") el.double else null }

    private fun JsonObject.reqInt(key: String): Int =
        this[key]?.jsonPrimitive?.double?.toInt() ?: error("Missing int key '$key'")

    private fun JsonObject.optInt(key: String): Int? =
        this[key]?.let { el -> if (el is JsonPrimitive && el.content != "null") el.double.toInt() else null }

    private fun JsonObject.optIntList(key: String): List<Int>? =
        this[key]?.jsonArray?.map { it.jsonPrimitive.double.toInt() }

    private fun JsonObject.reqLong(key: String): Long =
        this[key]?.jsonPrimitive?.long ?: error("Missing long key '$key'")

    private fun JsonObject.reqBool(key: String): Boolean =
        this[key]?.jsonPrimitive?.boolean ?: error("Missing boolean key '$key'")
}
