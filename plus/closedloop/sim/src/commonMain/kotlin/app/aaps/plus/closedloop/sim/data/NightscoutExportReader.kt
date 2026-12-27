package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.HasIDs
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.IDs
import app.aaps.core.data.model.PS
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TT
import app.aaps.core.data.model.TimeStamped
import app.aaps.core.data.model.TrendArrow
import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetAt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs
import kotlin.time.Instant

/** The text of each exported collection. A collection split over several files is several entries. */
data class NightscoutExport(
    val entries: List<String> = emptyList(),
    val treatments: List<String> = emptyList(),
    val deviceStatus: List<String> = emptyList(),
    val profiles: List<String> = emptyList()
)

/**
 * [zoneIsGuess] reports [zoneId] as an assumption, because neither the user nor the export named it.
 * [entryUnits] settles exports whose `entries` name no unit; Nightscout itself always stores mg/dL there.
 * [fallbackInsulin] stands in for records without an insulin curve; a `dia` in the record's own profile wins over it.
 */
data class NightscoutReadOptions(
    val zoneId: String,
    val zoneIsGuess: Boolean = false,
    val label: String = "nightscout-export",
    val startMs: Long? = null,
    val endMs: Long? = null,
    val entryUnits: GlucoseUnit? = null,
    val fallbackInsulin: ICfg = ICfg("assumed rapid-acting", peak = 75, dia = 5.0, concentration = 1.0)
)

/** Reads Nightscout JSON as API v1, API v3 or `mongoexport` writes it, whoever uploaded it. */
object NightscoutExportReader {

    fun read(export: NightscoutExport, options: NightscoutReadOptions): HistoricalDataset = NightscoutExportParser(options).read(export)

    /** The `timezone` of the newest profile document. Nightscout writes some in capitals, as in `ETC/GMT+1`. */
    fun zoneIdOf(export: NightscoutExport): String? {
        val newest = export.profiles.flatMap(LenientJson::documents).filterIsInstance<JsonObject>()
            .sortedByDescending { parseTimeOrNull(it.text("startDate"), TimeZone.UTC) ?: 0L }
        return newest.firstNotNullOfOrNull { document ->
            val name = document.text("defaultProfile")
            val zone = (document["store"] as? JsonObject)?.let { store -> name?.let { store[it] as? JsonObject } }?.text("timezone") ?: document.text("timezone")
            zone?.let { wanted -> TimeZone.availableZoneIds.firstOrNull { it.equals(wanted.trim(), ignoreCase = true) } }
        }
    }
}

private class NightscoutExportParser(private val options: NightscoutReadOptions) {

    private val zone = TimeZone.of(options.zoneId)
    private val tally = linkedMapOf<Pair<DataGapKind, String>, Int>()

    private val boluses = mutableListOf<BS>()
    private val carbs = mutableListOf<CA>()
    private val tempBasals = mutableListOf<TB>()
    private val extendedBoluses = mutableListOf<EB>()
    private val effectiveProfiles = mutableListOf<EPS>()
    private val profileSwitches = mutableListOf<PS>()
    private val tempTargets = mutableListOf<TT>()
    private val therapyEvents = mutableListOf<TE>()
    private val tempBasalEnds = mutableListOf<Long>()
    private val extendedBolusEnds = mutableListOf<Long>()
    private val tempTargetEnds = mutableListOf<Long>()
    private var stores = emptyList<ProfileStore>()

    private class Header(val timestamp: Long, val utcOffset: Long, val isValid: Boolean, val ids: IDs)

    fun read(export: NightscoutExport): HistoricalDataset {
        if (options.zoneIsGuess) count(DataGapKind.TIME_ZONE_ASSUMED, "The export names no time zone; days and schedules are read in ${options.zoneId}")
        stores = documents(export.profiles).map { ProfileJson.parseStore(it, zone, ::insulinWithDia) }.sortedBy { it.startMs }
        stores.forEach { store -> repeat(store.unreadable.size) { count(DataGapKind.UNREADABLE_PROFILE, "Profile store entries without a usable schedule or unit") } }

        val glucose = dropRepeats(documents(export.entries).mapNotNull(::glucose), "entries") { it.timestamp }
        documents(export.treatments).forEach(::treatment)
        val decisions = documents(export.deviceStatus).flatMap(::decisions)

        val times = glucose.map { it.timestamp }
        val start = options.startMs ?: times.minOrNull()
        val end = options.endMs ?: times.maxOrNull()?.plus(READING_SPAN_MS)
        require(start != null && end != null) { "The export has no readable glucose entries, so it needs an explicit time range" }

        return HistoricalDataset(
            source = DatasetSource.NIGHTSCOUT,
            label = options.label,
            zoneId = options.zoneId,
            windowStartMs = start,
            windowEndMs = end,
            glucose = glucose,
            boluses = dropRepeats(boluses, "boluses") { Triple(it.timestamp, it.type, it.amount) },
            carbs = dropRepeats(carbs, "carbs") { it.timestamp to it.amount },
            tempBasals = endAt(dropRepeats(tempBasals, "temporary basals") { Triple(it.timestamp, it.rate, it.isAbsolute) }, tempBasalEnds, { it.end }) { tb, duration ->
                tb.copy(duration = duration)
            },
            extendedBoluses = endAt(dropRepeats(extendedBoluses, "extended boluses") { it.timestamp to it.amount }, extendedBolusEnds, { it.end }) { eb, duration ->
                eb.copy(duration = duration, amount = eb.amount * duration / eb.duration)
            },
            effectiveProfiles = dropRepeats(effectiveProfiles, "effective profiles") { it.timestamp },
            profileSwitches = dropRepeats(profileSwitches, "profile switches") { it.timestamp },
            tempTargets = endAt(dropRepeats(tempTargets, "temporary targets") { it.timestamp }, tempTargetEnds, { it.end }) { tt, duration ->
                tt.copy(duration = duration)
            },
            therapyEvents = dropRepeats(therapyEvents, "therapy events") { Triple(it.timestamp, it.type, it.note) },
            decisions = DecisionJson.onePerCycle(decisions),
            staticProfiles = stores.mapNotNull { store ->
                (store.schedules[store.defaultProfile] ?: store.schedules.values.singleOrNull())?.let { DatedProfile(store.startMs, it) }
            },
            readerGaps = tally.map { (key, n) -> DataGap(key.first, key.second, n) }
        )
    }

    private fun documents(texts: List<String>): List<JsonObject> {
        val rows: List<JsonElement> = texts.flatMap(LenientJson::documents)
        val objects = rows.filterIsInstance<JsonObject>()
        repeat(rows.size - objects.size) { count(DataGapKind.MALFORMED_ROWS_DROPPED, "Rows that are not documents") }
        // Exports overlap and Nightscout keeps edits, so of one identifier only the last modified counts.
        val latest = linkedMapOf<String, JsonObject>()
        objects.forEachIndexed { i, row ->
            val id = row.text("identifier") ?: row.text("_id") ?: "row-$i"
            val known = latest[id]
            if (known != null) count(DataGapKind.DUPLICATES_DROPPED, "Documents repeated under one identifier")
            if (known == null || (row.long("srvModified") ?: 0L) >= (known.long("srvModified") ?: 0L)) latest[id] = row
        }
        return latest.values.toList()
    }

    private fun glucose(row: JsonObject): GV? {
        val type = row.text("type")
        if (type != null && type != "sgv") {
            count(DataGapKind.UNSUPPORTED_RECORDS_IGNORED, "Entries of type '$type'")
            return null
        }
        val header = header(row, "date", "mills", "dateString", "sysTime")
        val sgv = row.number("sgv")
        if (header == null || sgv == null) {
            count(DataGapKind.MALFORMED_ROWS_DROPPED, "Glucose entries without a usable time or value")
            return null
        }
        val named = ProfileJson.unitOrNull(row.text("units"))
        val unit = named ?: options.entryUnits ?: GlucoseUnit.MGDL
        if (named == null && options.entryUnits == null && sgv >= MIN_PLAUSIBLE_MMOL && sgv < MAX_PLAUSIBLE_MMOL && sgv != sgv.toLong().toDouble()) {
            count(DataGapKind.UNIT_AMBIGUITY, "Glucose entries that look like mmol/L but name no unit; read as mg/dL, so out of range. Set the entry unit if they are mmol/L")
        }
        return GV(
            isValid = header.isValid,
            ids = header.ids,
            timestamp = header.timestamp,
            utcOffset = header.utcOffset,
            raw = row.number("filtered")?.takeIf { it > 0.0 }?.let { toMgdl(it, unit) },
            value = toMgdl(sgv, unit),
            trendArrow = TrendArrow.fromString(row.text("direction")),
            noise = row.number("noise"),
            sourceSensor = SourceSensor.fromString(row.text("device"))
        )
    }

    private fun treatment(row: JsonObject) {
        val header = header(row, "date", "mills", "timestamp", "created_at")
        if (header == null) {
            count(DataGapKind.MALFORMED_ROWS_DROPPED, "Treatments without a usable time")
            return
        }
        val eventType = row.text("eventType").orEmpty()
        val recognised = when {
            eventType == "Temp Basal" || eventType == "Temp Basal Start" -> tempBasal(row, header)
            eventType == "Temp Basal End" -> endsAt(tempBasalEnds, header)
            eventType == "Combo Bolus" -> comboBolus(row, header)
            eventType == "Temporary Target" -> tempTarget(row, header)
            eventType == "Temporary Target Cancel" -> endsAt(tempTargetEnds, header)
            eventType == "Profile Switch" -> profileSwitch(row, header)
            eventType == "Note" && row.text("originalProfileName") != null -> effectiveProfile(row, header)
            // One Nightscout document may hold both a dose and a meal.
            else -> {
                val dosed = bolus(row, header)
                val ate = carbs(row, header)
                dosed || ate || therapyEvent(row, header, eventType)
            }
        }
        if (!recognised) count(DataGapKind.UNSUPPORTED_RECORDS_IGNORED, "Treatments of type '$eventType'")
    }

    /** A deleted cancellation ended nothing. */
    private fun endsAt(ends: MutableList<Long>, header: Header): Boolean {
        if (header.isValid) ends += header.timestamp
        return true
    }

    private fun bolus(row: JsonObject, header: Header): Boolean {
        val amount = row.number("insulin")?.takeIf { it > 0.0 } ?: return false
        val eventType = row.text("eventType").orEmpty()
        val type = when {
            row.text("type").equals("PRIMING", ignoreCase = true) || eventType.contains("prime", ignoreCase = true) -> BS.Type.PRIMING
            row.text("type").equals("SMB", ignoreCase = true) || row.flag("isSMB") == true || eventType == "SMB" -> BS.Type.SMB
            else -> BS.Type.NORMAL
        }
        boluses += BS(
            isValid = header.isValid, ids = header.ids, timestamp = header.timestamp, utcOffset = header.utcOffset, amount = amount, type = type,
            notes = row.text("notes"), isBasalInsulin = row.flag("isBasalInsulin") == true, iCfg = insulin(row, header.timestamp)
        )
        return true
    }

    private fun carbs(row: JsonObject, header: Header): Boolean {
        val grams = row.number("carbs")?.takeIf { it != 0.0 } ?: return false
        if (abs(grams) > MAX_CARBS_GRAMS) {
            count(DataGapKind.MALFORMED_ROWS_DROPPED, "Carb entries over 400 g")
            return true
        }
        carbs += CA(
            isValid = header.isValid, ids = header.ids, timestamp = header.timestamp, utcOffset = header.utcOffset,
            duration = (durationMs(row) ?: 0L).coerceIn(0L, MAX_CARBS_DURATION_MS), amount = grams, notes = row.text("notes")
        )
        return true
    }

    private fun tempBasal(row: JsonObject, header: Header): Boolean {
        row.document("extendedEmulated")?.let { return extendedBolus(it, header, it.number("enteredinsulin"), emulatesTempBasal = true) }
        val duration = durationMs(row)
        if (duration == 0L) {
            return endsAt(tempBasalEnds, header)
        }
        // Nightscout stores percent as the change from the profile basal: -100 stops it, 0 leaves it alone.
        val percent = row.number("percent")?.plus(100.0)
        val absolute = row.number("absolute") ?: row.number("rate").takeIf { percent == null }
        val rate = absolute ?: percent
        if (duration == null || rate == null || rate < 0.0) {
            count(DataGapKind.MALFORMED_ROWS_DROPPED, "Temporary basals without a usable rate or duration")
            return true
        }
        tempBasals += TB(
            isValid = header.isValid, ids = header.ids, timestamp = header.timestamp, utcOffset = header.utcOffset,
            type = TB.Type.fromString(row.text("type")), isAbsolute = absolute != null, rate = rate, duration = duration
        )
        return true
    }

    private fun comboBolus(row: JsonObject, header: Header): Boolean {
        val entered = row.number("enteredinsulin")
        // Careportal splits the entered total and repeats the immediate part as `insulin`; AAPS sends only the extended part.
        val extendedPart = row.number("splitExt")?.let { split -> entered?.times(split / 100.0) } ?: entered
        val immediate = bolus(row, header)
        carbs(row, header)
        if (durationMs(row) == 0L && !immediate) {
            return endsAt(extendedBolusEnds, header)
        }
        if (immediate && (extendedPart ?: 0.0) <= 0.0) return true
        return extendedBolus(row, header, extendedPart, row.flag("isEmulatingTempBasal") == true)
    }

    private fun extendedBolus(row: JsonObject, header: Header, units: Double?, emulatesTempBasal: Boolean): Boolean {
        val duration = durationMs(row)
        if (units == null || units <= 0.0 || duration == null || duration == 0L) {
            count(DataGapKind.MALFORMED_ROWS_DROPPED, "Extended boluses without a usable amount or duration")
            return true
        }
        extendedBoluses += EB(
            isValid = header.isValid && row.flag("isValid") != false, ids = header.ids, timestamp = header.timestamp, utcOffset = header.utcOffset,
            duration = duration, amount = units, isEmulatingTempBasal = emulatesTempBasal
        )
        return true
    }

    private fun tempTarget(row: JsonObject, header: Header): Boolean {
        val duration = durationMs(row)
        if (duration == 0L) {
            return endsAt(tempTargetEnds, header)
        }
        val low = row.number("targetBottom")
        val high = row.number("targetTop")
        if (duration == null || low == null || high == null || low <= 0.0 || high <= 0.0) {
            count(DataGapKind.MALFORMED_ROWS_DROPPED, "Temporary targets without a usable range or duration")
            return true
        }
        val unit = ProfileJson.unitOrNull(row.text("units")) ?: if (high < MAX_PLAUSIBLE_MMOL) {
            count(DataGapKind.UNIT_AMBIGUITY, "Temporary targets without a unit, read as mmol/L because no target is that low in mg/dL")
            GlucoseUnit.MMOL
        } else {
            GlucoseUnit.MGDL
        }
        tempTargets += TT(
            isValid = header.isValid, ids = header.ids, timestamp = header.timestamp, utcOffset = header.utcOffset,
            reason = TT.Reason.fromString(row.text("reason")), highTarget = toMgdl(high, unit), lowTarget = toMgdl(low, unit), duration = duration
        )
        return true
    }

    private fun profileSwitch(row: JsonObject, header: Header): Boolean {
        val name = row.text("originalProfileName") ?: row.text("profile").orEmpty()
        val schedule = row.document("profileJson")?.let { ProfileJson.parse(name, it, row.text("units"), ::insulinWithDia) }
            ?: stores.lastOrNull { it.startMs <= header.timestamp && name in it.schedules }?.schedules?.get(name)
        if (schedule == null) {
            count(DataGapKind.UNREADABLE_PROFILE, "Profile switches whose profile is neither embedded nor in the profile store")
            return true
        }
        val shift = row.long("timeshift") ?: 0L
        profileSwitches += PS(
            isValid = header.isValid, ids = header.ids, timestamp = header.timestamp, utcOffset = header.utcOffset,
            basalBlocks = schedule.basalBlocks, isfBlocks = schedule.isfBlocks, icBlocks = schedule.icBlocks, targetBlocks = schedule.targetBlocks,
            glucoseUnit = schedule.glucoseUnit, profileName = name,
            // Careportal writes hours, AAPS writes milliseconds.
            timeshift = if (abs(shift) <= 24) shift * MS_PER_HOUR else shift,
            percentage = row.long("percentage")?.toInt() ?: 100,
            duration = row.long("originalDuration") ?: durationMs(row) ?: 0L,
            iCfg = explicitInsulin(row) ?: schedule.iCfg
        )
        return true
    }

    private fun effectiveProfile(row: JsonObject, header: Header): Boolean {
        val name = row.text("originalProfileName").orEmpty()
        val schedule = row.document("profileJson")?.let { ProfileJson.parse(name, it, row.text("units"), ::insulinWithDia) }
        if (schedule == null) {
            count(DataGapKind.UNREADABLE_PROFILE, "Effective profiles without a usable schedule or unit")
            return true
        }
        effectiveProfiles += EPS(
            isValid = header.isValid, ids = header.ids, timestamp = header.timestamp, utcOffset = header.utcOffset,
            basalBlocks = schedule.basalBlocks, isfBlocks = schedule.isfBlocks, icBlocks = schedule.icBlocks, targetBlocks = schedule.targetBlocks,
            glucoseUnit = schedule.glucoseUnit, originalProfileName = name,
            originalCustomizedName = row.text("originalCustomizedName") ?: name,
            originalTimeshift = row.long("originalTimeshift") ?: 0L,
            originalPercentage = row.long("originalPercentage")?.toInt() ?: 100,
            originalDuration = row.long("originalDuration") ?: 0L,
            originalEnd = row.long("originalEnd") ?: 0L,
            iCfg = explicitInsulin(row) ?: schedule.iCfg
        )
        return true
    }

    private fun therapyEvent(row: JsonObject, header: Header, eventType: String): Boolean {
        val type = TE.Type.fromString(eventType)
        if (type == TE.Type.NONE || type == TE.Type.BOLUS_WIZARD) return false
        therapyEvents += TE(
            isValid = header.isValid, ids = header.ids, timestamp = header.timestamp, utcOffset = header.utcOffset, duration = durationMs(row) ?: 0L,
            type = type, note = row.text("notes"), enteredBy = row.text("enteredBy"), glucose = row.number("glucose"),
            glucoseUnit = ProfileJson.unitOrNull(row.text("units")) ?: GlucoseUnit.MGDL
        )
        return true
    }

    private fun decisions(row: JsonObject): List<RecordedDecision> {
        val openAps = row["openaps"] as? JsonObject ?: return emptyList()
        val time = timeOf(row, "date", "mills", "created_at")
        val found = listOf("suggested" to DecisionOrigin.NIGHTSCOUT_SUGGESTED, "enacted" to DecisionOrigin.NIGHTSCOUT_ENACTED).mapNotNull { (key, origin) ->
            openAps.document(key)?.takeIf { it.isNotEmpty() }?.let { it to origin }
        }
        return found.mapNotNull { (document, origin) ->
            DecisionJson.parse(document, origin, time, zone).also {
                if (it == null) count(DataGapKind.UNREADABLE_RECORDED_DECISIONS, "Device statuses without a usable decision time")
            }
        }
    }

    private fun header(row: JsonObject, vararg timeKeys: String): Header? {
        val timestamp = timeOf(row, *timeKeys) ?: return null
        val offsetMinutes = row.long("utcOffset")
        return Header(
            timestamp = timestamp,
            utcOffset = offsetMinutes?.times(60_000L) ?: (zone.offsetAt(Instant.fromEpochMilliseconds(timestamp)).totalSeconds * 1000L),
            isValid = row.flag("isValid") != false,
            ids = IDs(nightscoutId = row.text("identifier") ?: row.text("_id"), pumpId = row.long("pumpId"), pumpSerial = row.text("pumpSerial"))
        )
    }

    private fun timeOf(row: JsonObject, vararg keys: String): Long? {
        for (key in keys) {
            val text = row.text(key) ?: continue
            val time = parseTimeOrNull(text, zone) ?: continue
            if (lacksOffset(text)) {
                count(DataGapKind.TIME_ZONE_ASSUMED, "Times without an offset, read in ${options.zoneId}")
            }
            return time
        }
        return null
    }

    private fun durationMs(row: JsonObject): Long? =
        (row.long("durationInMilliseconds") ?: row.number("duration")?.let { (it * 60_000.0).toLong() })?.takeIf { it >= 0L }

    private fun explicitInsulin(row: JsonObject): ICfg? {
        val icfg = row.document("icfg") ?: return null
        return ICfg(
            insulinLabel = icfg.text("insulinLabel").orEmpty(),
            insulinEndTime = icfg.long("insulinEndTime") ?: return null,
            insulinPeakTime = icfg.long("insulinPeakTime") ?: return null,
            concentration = icfg.number("concentration") ?: 1.0
        ).takeIf { it.isUsable }
    }

    private fun insulin(row: JsonObject, timeMs: Long): ICfg {
        explicitInsulin(row)?.let { return it }
        count(DataGapKind.INSULIN_CONFIG_ASSUMED, "Boluses without an insulin curve; the profile's DIA or the reader's fallback is used")
        return stores.lastOrNull { it.startMs <= timeMs }?.let { it.schedules[it.defaultProfile] }?.iCfg ?: options.fallbackInsulin
    }

    private fun insulinWithDia(dia: Double?): ICfg =
        options.fallbackInsulin.deepClone().also { if (dia != null) it.setDia(dia) }

    private fun toMgdl(value: Double, unit: GlucoseUnit): Double =
        if (unit == GlucoseUnit.MGDL) value else value * Constants.MMOLL_TO_MGDL

    private fun <T : HasIDs, K> dropRepeats(records: List<T>, what: String, key: (T) -> K): List<T> {
        val distinct = records.sortedByDescending { it.isValid }.distinctBy(key)
        repeat(records.size - distinct.size) { count(DataGapKind.DUPLICATES_DROPPED, "Repeated $what under different identifiers") }
        return distinct
    }

    /** A record running at one of [ends] stops there, which is how an uploader cancels one. */
    private fun <T> endAt(records: List<T>, ends: List<Long>, end: (T) -> Long, withDuration: (T, Long) -> T): List<T>
        where T : HasIDs, T : TimeStamped {
        val sortedEnds = ends.sorted()
        return records.map { record ->
            val cut = sortedEnds.getOrNull(countStarted(sortedEnds, record.timestamp) { it })
            if (record.isValid && cut != null && cut < end(record)) withDuration(record, cut - record.timestamp) else record
        }
    }

    private fun count(kind: DataGapKind, detail: String) {
        val key = kind to detail
        tally[key] = (tally[key] ?: 0) + 1
    }

    private companion object {

        const val MS_PER_HOUR = 3_600_000L
        const val READING_SPAN_MS = 300_000L
        const val MIN_PLAUSIBLE_MMOL = 1.5
        const val MAX_PLAUSIBLE_MMOL = 36.0
        const val MAX_CARBS_GRAMS = 400.0
        const val MAX_CARBS_DURATION_MS = 10 * MS_PER_HOUR
    }
}
