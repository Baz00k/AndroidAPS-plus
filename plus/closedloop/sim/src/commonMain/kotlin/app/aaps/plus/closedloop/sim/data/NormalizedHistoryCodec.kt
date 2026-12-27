package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.PS
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TT
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.model.data.Block
import app.aaps.core.data.model.data.TargetBlock
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfile
import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetAt
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.time.Instant

class HistoryFormatException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** The first line of a file. */
@Serializable
private data class HistoryHeader(
    val schema: String,
    val source: DatasetSource,
    val label: String,
    val zoneId: String,
    val windowStartMs: Long,
    val windowEndMs: Long
)

/** Every later line, told apart by `type`. Times are epoch ms, durations ms, glucose and targets mg/dL, insulin U, carbs g. */
@Serializable
private sealed interface HistoryRecord {

    val t: Long

    @Serializable
    @SerialName("glucose")
    data class Glucose(
        override val t: Long, val mgdl: Double, val raw: Double? = null, val noise: Double? = null, val trend: String = "NONE", val sensor: String = "UNKNOWN",
        val valid: Boolean = true, val utcOffsetMs: Long? = null
    ) : HistoryRecord

    /** [kind] is NORMAL, SMB or PRIMING. */
    @Serializable
    @SerialName("bolus")
    data class Bolus(
        override val t: Long, val units: Double, val kind: String = "NORMAL", val insulin: Insulin, val basalInsulin: Boolean = false,
        val notes: String? = null, val valid: Boolean = true, val utcOffsetMs: Long? = null
    ) : HistoryRecord

    @Serializable
    @SerialName("carbs")
    data class Carbs(override val t: Long, val grams: Double, val durationMs: Long = 0, val notes: String? = null, val valid: Boolean = true, val utcOffsetMs: Long? = null) : HistoryRecord

    /** Exactly one of [uph] and [percent] (100 is the scheduled rate). [kind] is a `TB.Type`. */
    @Serializable
    @SerialName("tempBasal")
    data class TempBasal(
        override val t: Long, val durationMs: Long, val uph: Double? = null, val percent: Double? = null, val kind: String = "NORMAL",
        val valid: Boolean = true, val utcOffsetMs: Long? = null
    ) : HistoryRecord

    @Serializable
    @SerialName("extendedBolus")
    data class ExtendedBolus(
        override val t: Long, val durationMs: Long, val units: Double, val emulatesTempBasal: Boolean = false, val valid: Boolean = true, val utcOffsetMs: Long? = null
    ) : HistoryRecord

    @Serializable
    @SerialName("tempTarget")
    data class TempTarget(
        override val t: Long, val durationMs: Long, val lowMgdl: Double, val highMgdl: Double, val reason: String = "CUSTOM", val valid: Boolean = true, val utcOffsetMs: Long? = null
    ) : HistoryRecord

    /** The profile the pump confirmed, percentage and shift already applied; `requested*` is what had been asked for. */
    @Serializable
    @SerialName("effectiveProfile")
    data class EffectiveProfile(
        override val t: Long, val schedule: Schedule, val requestedName: String = "", val requestedPercentage: Int = 100, val requestedShiftMs: Long = 0,
        val requestedDurationMs: Long = 0, val requestedEndMs: Long = 0, val valid: Boolean = true, val utcOffsetMs: Long? = null
    ) : HistoryRecord

    /** A requested profile, percentage and shift still to be applied. [durationMs] 0 is permanent. */
    @Serializable
    @SerialName("profileSwitch")
    data class ProfileSwitch(
        override val t: Long, val schedule: Schedule, val percentage: Int = 100, val shiftMs: Long = 0, val durationMs: Long = 0, val valid: Boolean = true, val utcOffsetMs: Long? = null
    ) : HistoryRecord

    /** A profile nobody recorded switching to. A [derived] one was estimated and holds only until [endMs]. */
    @Serializable
    @SerialName("profile")
    data class Profile(
        override val t: Long, val schedule: Schedule, val percentage: Int = 100, val shiftHours: Int = 0, val derived: Boolean = false, val endMs: Long = Long.MAX_VALUE
    ) : HistoryRecord

    @Serializable
    @SerialName("event")
    data class Event(
        override val t: Long, val kind: String, val durationMs: Long = 0, val note: String? = null, val glucose: Double? = null, val glucoseUnits: String = "mg/dl",
        val valid: Boolean = true, val utcOffsetMs: Long? = null
    ) : HistoryRecord

    /** What the recorded controller asked for. Without [uph] and [durationMinutes] it left the running basal alone. */
    @Serializable
    @SerialName("decision")
    data class Decision(
        override val t: Long, val origin: DecisionOrigin, val algorithm: String? = null, val uph: Double? = null, val durationMinutes: Int? = null, val smbUnits: Double? = null,
        val eventualBgMgdl: Double? = null, val iobUnits: Double? = null, val cobGrams: Double? = null, val sensitivityRatio: Double? = null, val variableSensMgdl: Double? = null,
        val mealData: JsonObject? = null, val oapsProfile: JsonObject? = null, val reason: String = "", val timeIsUpload: Boolean = false
    ) : HistoryRecord

    /** Something the source does not say. [t] is its start, 0 when it concerns the whole file. */
    @Serializable
    @SerialName("gap")
    data class Gap(override val t: Long = 0, val kind: DataGapKind, val detail: String, val count: Int = 1, val endMs: Long? = null) : HistoryRecord
}

@Serializable
private data class Insulin(val name: String = "", val diaMs: Long, val peakMs: Long, val concentration: Double = 1.0)

@Serializable
private data class Step(val durationMs: Long, val value: Double)

@Serializable
private data class TargetStep(val durationMs: Long, val low: Double, val high: Double)

/** Steps from midnight that add up to 24 h. [units] applies to [isf] and [target]. */
@Serializable
private data class Schedule(val name: String = "", val units: String, val basal: List<Step>, val isf: List<Step>, val ic: List<Step>, val target: List<TargetStep>, val insulin: Insulin)

/**
 * One person's history as NDJSON: a header line, then one record per line in any order. This is the format other tools
 * should convert into; docs/closed-loop/replay.md describes it for them.
 *
 * The reader refuses what it does not know, by line number: a misspelt optional field would otherwise change the
 * therapy without a word. Database, Nightscout and pump identifiers are not written.
 */
object NormalizedHistoryCodec {

    const val SCHEMA = "aapsplus-history-v1"

    private const val MS_PER_DAY = 86_400_000L
    private const val MIN_EPOCH_MS = 978_307_200_000L
    private const val MAX_EPOCH_MS = 4_102_444_800_000L

    /** Refuses NaN and infinities both ways, `1e999` included. */
    private val json = Json {
        classDiscriminator = "type"
    }

    /** For [MealData] and [OapsProfile], which belong to upstream and may gain fields without a new schema version. */
    private val lenient = Json {
        ignoreUnknownKeys = true
        allowSpecialFloatingPointValues = true
        coerceInputValues = true
        encodeDefaults = true
    }

    fun write(dataset: HistoricalDataset, out: Appendable) {
        val header = with(dataset) { HistoryHeader(SCHEMA, source, label, zoneId, windowStartMs, windowEndMs) }
        out.append(json.encodeToString(HistoryHeader.serializer(), header)).append('\n')
        val unwritable = linkedMapOf<String, Int>()
        fun line(record: HistoryRecord) = json.encodeToString(HistoryRecord.serializer(), record)
        records(dataset).forEach { record ->
            val line = try {
                validate(record)
                line(record)
            } catch (_: IllegalArgumentException) {
                val type = record::class.simpleName.orEmpty()
                unwritable[type] = (unwritable[type] ?: 0) + 1
                return@forEach
            }
            out.append(line).append('\n')
        }
        unwritable.forEach { (type, count) ->
            out.append(line(HistoryRecord.Gap(kind = DataGapKind.MALFORMED_ROWS_DROPPED, detail = "$type records with values $SCHEMA does not allow, left out of the export", count = count))).append('\n')
        }
    }

    fun read(lines: Sequence<String>): HistoricalDataset {
        val numbered = lines.mapIndexed { i, line -> i + 1 to line.removePrefix("\uFEFF").trim() }.filter { it.second.isNotEmpty() }.iterator()
        if (!numbered.hasNext()) throw HistoryFormatException("The file is empty")
        val header = numbered.next().let { (number, line) -> parse(number) { header(line) } }
        val builder = Builder(header)
        while (numbered.hasNext()) {
            val (number, line) = numbered.next()
            parse(number) { builder.add(json.decodeFromString(HistoryRecord.serializer(), line)) }
        }
        return builder.build()
    }

    private fun header(line: String): HistoryHeader {
        val schema = LenientJson.objectOrNull(line)?.text("schema")
        require(schema == SCHEMA) { "expected a header with \"schema\":\"$SCHEMA\", found ${schema?.let { "\"$it\"" } ?: "none"}" }
        return json.decodeFromString(HistoryHeader.serializer(), line).also {
            TimeZone.of(it.zoneId)
            requireTime(it.windowStartMs)
            requireTime(it.windowEndMs)
            require(it.windowEndMs > it.windowStartMs) { "the window ends at ${it.windowEndMs}, before it starts" }
        }
    }

    private fun <T> parse(number: Int, read: () -> T): T = try {
        read()
    } catch (e: IllegalArgumentException) {
        // SerializationException is one too. Its later lines quote the input, which is personal.
        throw HistoryFormatException("Line $number: ${e.message?.lineSequence()?.first()}", e.takeIf { it !is SerializationException })
    }

    private fun requireTime(timeMs: Long) = require(timeMs in MIN_EPOCH_MS until MAX_EPOCH_MS) { "$timeMs is no time in epoch milliseconds" }

    private fun requireDuration(durationMs: Long, min: Long = 0) = require(durationMs >= min) { "duration $durationMs ms is below $min" }

    /** What the types leave open. The writer checks it too, so that every file it writes can be read. */
    private fun validate(record: HistoryRecord) {
        // A profile may be dated "since always", and a gap may have no start.
        if (record !is HistoryRecord.Gap && record !is HistoryRecord.Profile) requireTime(record.t)
        when (record) {
            is HistoryRecord.Glucose, is HistoryRecord.Bolus, is HistoryRecord.Gap -> Unit
            is HistoryRecord.Carbs            -> requireDuration(record.durationMs)
            is HistoryRecord.ExtendedBolus    -> requireDuration(record.durationMs, 1)
            is HistoryRecord.Event            -> requireDuration(record.durationMs)
            is HistoryRecord.EffectiveProfile -> validate(record.schedule)

            is HistoryRecord.TempBasal        -> {
                requireDuration(record.durationMs, 1)
                require((record.uph == null) != (record.percent == null)) { "a temporary basal has either uph or percent" }
            }

            is HistoryRecord.TempTarget       -> {
                requireDuration(record.durationMs)
                require(HistoricalDataset.isTargetRange(record.lowMgdl, record.highMgdl)) { "a target needs lowMgdl over 0 and highMgdl of at least that" }
            }

            is HistoryRecord.ProfileSwitch    -> {
                requireDuration(record.durationMs)
                validate(record.schedule)
            }

            is HistoryRecord.Profile          -> {
                validate(record.schedule)
                if (record.derived) {
                    requireTime(record.t)
                    require(record.endMs > record.t && record.endMs < Long.MAX_VALUE) { "a derived profile needs an endMs after its start" }
                }
            }

            is HistoryRecord.Decision         -> {
                require((record.uph == null) == (record.durationMinutes == null)) { "a decision has both uph and durationMinutes or neither" }
                require(listOfNotNull(record.mealData, record.oapsProfile).all { it.isFinite() }) { "a decision's own inputs hold a number that is not finite" }
            }
        }
    }

    private fun validate(schedule: Schedule) = with(schedule) {
        mapOf("basal" to basal.map { it.durationMs }, "isf" to isf.map { it.durationMs }, "ic" to ic.map { it.durationMs }, "target" to target.map { it.durationMs }).forEach { (what, steps) ->
            // Bounded one by one, because the sum of unbounded ones can wrap around to 24 h.
            require(steps.all { it in 1..MS_PER_DAY } && steps.sum() == MS_PER_DAY) { "the $what steps do not add up to 24 h" }
        }
    }

    private fun JsonObject.isFinite() = values.all { (it as? JsonPrimitive)?.doubleOrNull?.isFinite() ?: true }

    private inline fun <reified E : Enum<E>> named(name: String): E =
        enumValues<E>().firstOrNull { it.name == name } ?: throw IllegalArgumentException("unknown value \"$name\"; known are ${enumValues<E>().joinToString { it.name }}")

    private class Builder(private val header: HistoryHeader) {

        private val zone = TimeZone.of(header.zoneId)
        private val glucose = mutableListOf<GV>()
        private val boluses = mutableListOf<BS>()
        private val carbs = mutableListOf<CA>()
        private val tempBasals = mutableListOf<TB>()
        private val extendedBoluses = mutableListOf<EB>()
        private val tempTargets = mutableListOf<TT>()
        private val effectiveProfiles = mutableListOf<EPS>()
        private val profileSwitches = mutableListOf<PS>()
        private val staticProfiles = mutableListOf<DatedProfile>()
        private val derivedProfiles = mutableListOf<DatedProfile>()
        private val events = mutableListOf<TE>()
        private val decisions = mutableListOf<RecordedDecision>()
        private val gaps = mutableListOf<DataGap>()

        private fun offset(record: HistoryRecord, given: Long?) = given ?: (zone.offsetAt(Instant.fromEpochMilliseconds(record.t)).totalSeconds * 1000L)

        fun add(record: HistoryRecord) {
            validate(record)
            when (record) {
                is HistoryRecord.Glucose -> with(record) {
                    glucose += GV(
                        isValid = valid, timestamp = t, utcOffset = offset(this, utcOffsetMs), raw = raw, value = mgdl, trendArrow = named(trend), noise = noise, sourceSensor = named(sensor)
                    )
                }

                is HistoryRecord.Bolus -> with(record) {
                    boluses += BS(isValid = valid, timestamp = t, utcOffset = offset(this, utcOffsetMs), amount = units, type = named(kind), notes = notes, isBasalInsulin = basalInsulin, iCfg = insulin.toICfg())
                }

                is HistoryRecord.Carbs -> with(record) {
                    carbs += CA(isValid = valid, timestamp = t, utcOffset = offset(this, utcOffsetMs), duration = durationMs, amount = grams, notes = notes)
                }

                is HistoryRecord.TempBasal -> with(record) {
                    tempBasals += TB(isValid = valid, timestamp = t, utcOffset = offset(this, utcOffsetMs), type = named(kind), isAbsolute = uph != null, rate = uph ?: percent!!, duration = durationMs)
                }

                is HistoryRecord.ExtendedBolus -> with(record) {
                    extendedBoluses += EB(isValid = valid, timestamp = t, utcOffset = offset(this, utcOffsetMs), duration = durationMs, amount = units, isEmulatingTempBasal = emulatesTempBasal)
                }

                is HistoryRecord.TempTarget -> with(record) {
                    tempTargets += TT(isValid = valid, timestamp = t, utcOffset = offset(this, utcOffsetMs), reason = named(reason), highTarget = highMgdl, lowTarget = lowMgdl, duration = durationMs)
                }

                is HistoryRecord.EffectiveProfile -> with(record) {
                    effectiveProfiles += EPS(
                        isValid = valid, timestamp = t, utcOffset = offset(this, utcOffsetMs), basalBlocks = schedule.basal(), isfBlocks = schedule.isf(), icBlocks = schedule.ic(),
                        targetBlocks = schedule.target(), glucoseUnit = schedule.unit(), originalProfileName = requestedName, originalCustomizedName = schedule.name,
                        originalTimeshift = requestedShiftMs, originalPercentage = requestedPercentage, originalDuration = requestedDurationMs, originalEnd = requestedEndMs,
                        iCfg = schedule.insulin.toICfg()
                    )
                }

                is HistoryRecord.ProfileSwitch -> with(record) {
                    profileSwitches += PS(
                        isValid = valid, timestamp = t, utcOffset = offset(this, utcOffsetMs), basalBlocks = schedule.basal(), isfBlocks = schedule.isf(), icBlocks = schedule.ic(),
                        targetBlocks = schedule.target(), glucoseUnit = schedule.unit(), profileName = schedule.name, timeshift = shiftMs, percentage = percentage, duration = durationMs,
                        iCfg = schedule.insulin.toICfg()
                    )
                }

                is HistoryRecord.Profile -> with(record) {
                    val schedule = with(schedule) { ProfileSchedule(name, basal(), isf(), ic(), target(), unit(), insulin.toICfg(), percentage, shiftHours) }
                    (if (derived) derivedProfiles else staticProfiles) += DatedProfile(t, schedule, endMs)
                }

                is HistoryRecord.Event -> with(record) {
                    events += TE(isValid = valid, timestamp = t, utcOffset = offset(this, utcOffsetMs), duration = durationMs, type = named(kind), note = note, glucose = glucose, glucoseUnit = unit(glucoseUnits))
                }

                is HistoryRecord.Decision -> with(record) {
                    decisions += RecordedDecision(
                        t, origin, algorithm, uph, durationMinutes, smbUnits, eventualBgMgdl, iobUnits, cobGrams, sensitivityRatio, variableSensMgdl,
                        inputs(MealData.serializer(), mealData), inputs(OapsProfile.serializer(), oapsProfile), reason, timeIsUpload
                    )
                }

                is HistoryRecord.Gap -> with(record) { gaps += DataGap(kind, detail, count, t.takeIf { it > 0 }, endMs) }
            }
        }

        private fun <T> inputs(serializer: KSerializer<T>, document: JsonObject?): T? = document?.let {
            try {
                lenient.decodeFromJsonElement(serializer, it)
            } catch (_: SerializationException) {
                gaps += DataGap(DataGapKind.UNREADABLE_RECORDED_DECISIONS, "A decision's own inputs do not fit this build")
                null
            }
        }

        fun build() = HistoricalDataset(
            header.source, header.label, header.zoneId, header.windowStartMs, header.windowEndMs, glucose, boluses, carbs, tempBasals, extendedBoluses, effectiveProfiles, profileSwitches,
            tempTargets, events, decisions, staticProfiles, derivedProfiles, gaps
        )
    }

    private fun records(dataset: HistoricalDataset): Sequence<HistoryRecord> = with(dataset) {
        sequence {
            readerGaps.forEach { yield(HistoryRecord.Gap(it.startMs ?: 0L, it.kind, it.detail, it.count, it.endMs)) }
            effectiveProfiles.forEach {
                val schedule = schedule(it.originalCustomizedName, it.glucoseUnit, it.basalBlocks, it.isfBlocks, it.icBlocks, it.targetBlocks, it.iCfg)
                yield(
                    HistoryRecord.EffectiveProfile(
                        it.timestamp, schedule, it.originalProfileName, it.originalPercentage, it.originalTimeshift, it.originalDuration, it.originalEnd, it.isValid, it.utcOffset
                    )
                )
            }
            profileSwitches.forEach {
                val schedule = schedule(it.profileName, it.glucoseUnit, it.basalBlocks, it.isfBlocks, it.icBlocks, it.targetBlocks, it.iCfg)
                yield(HistoryRecord.ProfileSwitch(it.timestamp, schedule, it.percentage, it.timeshift, it.duration, it.isValid, it.utcOffset))
            }
            staticProfiles.forEach { yield(profile(it, derived = false)) }
            derivedProfiles.forEach { yield(profile(it, derived = true)) }
            glucose.forEach { yield(HistoryRecord.Glucose(it.timestamp, it.value, it.raw.finite(), it.noise.finite(), it.trendArrow.name, it.sourceSensor.name, it.isValid, it.utcOffset)) }
            boluses.forEach { yield(HistoryRecord.Bolus(it.timestamp, it.amount, it.type.name, it.iCfg.toInsulin(), it.isBasalInsulin, it.notes, it.isValid, it.utcOffset)) }
            carbs.forEach { yield(HistoryRecord.Carbs(it.timestamp, it.amount, it.duration, it.notes, it.isValid, it.utcOffset)) }
            tempBasals.forEach {
                yield(HistoryRecord.TempBasal(it.timestamp, it.duration, it.rate.takeIf { _ -> it.isAbsolute }, it.rate.takeIf { _ -> !it.isAbsolute }, it.type.name, it.isValid, it.utcOffset))
            }
            extendedBoluses.forEach { yield(HistoryRecord.ExtendedBolus(it.timestamp, it.duration, it.amount, it.isEmulatingTempBasal, it.isValid, it.utcOffset)) }
            tempTargets.forEach { yield(HistoryRecord.TempTarget(it.timestamp, it.duration, it.lowTarget, it.highTarget, it.reason.name, it.isValid, it.utcOffset)) }
            therapyEvents.forEach {
                yield(HistoryRecord.Event(it.timestamp, it.type.name, it.duration, it.note, it.glucose.finite(), unitName(it.glucoseUnit), it.isValid, it.utcOffset))
            }
            var unwritableInputs = 0
            decisions.forEach {
                val mealData = it.mealData?.let { m -> document(MealData.serializer(), m) }
                val oapsProfile = it.oapsProfile?.let { p -> document(OapsProfile.serializer(), p) }
                if (mealData?.isFinite() == false || oapsProfile?.isFinite() == false) unwritableInputs++
                yield(
                    HistoryRecord.Decision(
                        it.timestampMs, it.origin, it.algorithm, it.rateUph, it.durationMinutes, it.smbUnits, it.eventualBgMgdl.finite(), it.iobUnits.finite(), it.cobGrams.finite(),
                        it.sensitivityRatio.finite(), it.variableSensMgdl.finite(), mealData?.takeIf { m -> m.isFinite() }, oapsProfile?.takeIf { p -> p.isFinite() }, it.reason,
                        it.timeIsUpload
                    )
                )
            }
            if (unwritableInputs > 0) {
                yield(HistoryRecord.Gap(kind = DataGapKind.UNREADABLE_RECORDED_DECISIONS, detail = "Decisions whose own inputs hold a number that is not finite", count = unwritableInputs))
            }
        }
    }

    private fun Double?.finite() = this?.takeIf { it.isFinite() }

    private fun <T> document(serializer: KSerializer<T>, value: T): JsonObject = lenient.encodeToJsonElement(serializer, value) as JsonObject

    private fun profile(dated: DatedProfile, derived: Boolean) = with(dated.schedule) {
        HistoryRecord.Profile(dated.startMs, schedule(name, glucoseUnit, basalBlocks, isfBlocks, icBlocks, targetBlocks, iCfg), percentage, timeshiftHours, derived, dated.endMs)
    }

    private fun schedule(name: String, unit: GlucoseUnit, basal: List<Block>, isf: List<Block>, ic: List<Block>, target: List<TargetBlock>, insulin: ICfg) =
        Schedule(name, unitName(unit), basal.steps(), isf.steps(), ic.steps(), target.map { TargetStep(it.duration, it.lowTarget, it.highTarget) }, insulin.toInsulin())

    private fun List<Block>.steps() = map { Step(it.duration, it.amount) }
    private fun List<Step>.blocks() = map { Block(it.durationMs, it.value) }
    private fun Schedule.basal() = basal.blocks()
    private fun Schedule.isf() = isf.blocks()
    private fun Schedule.ic() = ic.blocks()
    private fun Schedule.unit() = unit(units)
    private fun Schedule.target() = target.map { TargetBlock(it.durationMs, it.low, it.high) }

    private fun Insulin.toICfg() = ICfg(name, insulinEndTime = diaMs, insulinPeakTime = peakMs, concentration = concentration)
    private fun ICfg.toInsulin() = Insulin(insulinLabel, insulinEndTime, insulinPeakTime, concentration)
    private fun unitName(unit: GlucoseUnit) = if (unit == GlucoseUnit.MGDL) "mg/dl" else "mmol"
    private fun unit(name: String) = ProfileJson.unitOrNull(name) ?: throw IllegalArgumentException("unknown glucose unit \"$name\"; known are mg/dl and mmol")
}
