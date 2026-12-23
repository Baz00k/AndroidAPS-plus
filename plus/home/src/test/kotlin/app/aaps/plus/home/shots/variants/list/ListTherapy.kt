package app.aaps.plus.home.shots.variants.list

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.AutomaticBolus
import app.aaps.plus.home.Availability
import app.aaps.plus.home.Basal
import app.aaps.plus.home.BasalChange
import app.aaps.plus.home.EntryTarget
import app.aaps.plus.home.HomeAction
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeDestination
import app.aaps.plus.home.HomeIcons
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.LastRun
import app.aaps.plus.home.LoopMode
import app.aaps.plus.home.LoopState
import app.aaps.plus.home.ONE_LINE_SCALE
import app.aaps.plus.home.ProfileState
import app.aaps.plus.home.R
import app.aaps.plus.home.Suggestion
import app.aaps.plus.home.Supply
import app.aaps.plus.home.SupplyKind
import app.aaps.plus.home.SupplyLevel
import app.aaps.plus.home.Target
import app.aaps.plus.home.TargetSource
import app.aaps.plus.home.ageText
import app.aaps.plus.home.units
import java.util.Locale
import app.aaps.plus.home.valueText as supplyValue

/** The dose actions first and higher, then what the loop does. [width] is that of the group. */
@Composable
internal fun TherapyRows(state: HomeState, width: Dp, callbacks: HomeCallbacks) = Column(verticalArrangement = Arrangement.spacedBy(INNER_GAP)) {
    InsulinRow(state, width, callbacks)
    CarbsRow(state, width, callbacks)
    LoopRow(state.therapy.loop, state.therapy.basal, width, callbacks)
    TargetRow(state.therapy.target, width, callbacks)
    ProfileAndSupplies(state.therapy.profile, state.therapy.supplies, width, callbacks)
}

@Composable
private fun InsulinRow(state: HomeState, width: Dp, callbacks: HomeCallbacks) {
    val recordOnly = state.availabilityOf(HomeAction.INSULIN) == Availability.RecordOnly
    val name = RowName(HomeIcons.Syringe, stringResource(if (recordOnly) R.string.home_log_insulin else R.string.home_insulin))
    val value = state.insulinOnBoard?.let { RowValue(units(it), stringResource(R.string.home_unit_insulin), stringResource(R.string.home_on_board)) }
        ?: RowValue(stringResource(R.string.home_unknown), note = stringResource(R.string.home_on_board))
    val place = Place(top = true)
    val give = { callbacks.onOpen(HomeDestination.INSULIN) }
    val bolus = state.automaticBolus?.takeUnless { it is AutomaticBolus.Ended }
    if (bolus == null) ListRow(name, value, place, DOSE_ROW, width, give)
    else SplitRow(place, DOSE_ROW, width, name, give, value, onValue = { callbacks.onUse(EntryTarget.InsulinOnBoard) }, running = bolus.running(short = width < NARROW))
}

@Composable
private fun AutomaticBolus.running(short: Boolean): Running {
    val total = amount
    val text = when {
        this is AutomaticBolus.StopSent                                     -> stringResource(R.string.home_stop_sent)
        total == null                                                       -> stringResource(R.string.home_automatic_bolus)
        short || LocalDensity.current.fontScale > ONE_LINE_SCALE            -> stringResource(R.string.home_automatic_bolus_units_short, units(total))
        else                                                                -> stringResource(R.string.home_automatic_bolus_units, units(total))
    }
    val share = when (this) {
        is AutomaticBolus.Waiting -> 0f
        is AutomaticBolus.Running -> (given / amount).toFloat().coerceIn(0f, 1f)
        else                      -> null
    }
    return Running(text, share)
}

@Composable
private fun CarbsRow(state: HomeState, width: Dp, callbacks: HomeCallbacks) {
    val grams = state.carbs.onBoard?.let { "%.0f".format(Locale.getDefault(), it) }
    val unit = stringResource(R.string.home_unit_carbs)
    val required = state.carbs.required
    val label = stringResource(R.string.home_carbs)
    val open = { callbacks.onOpen(HomeDestination.CARBS) }
    if (required == null) ListRow(
        name = RowName(Icons.Filled.Restaurant, label),
        value = RowValue(grams ?: stringResource(R.string.home_unknown), unit.takeIf { grams != null }, stringResource(R.string.home_on_board)),
        place = Place(), minHeight = DOSE_ROW, width = width, onClick = open
    ) else ListRow(
        name = RowName(Icons.Filled.Restaurant, label, stringResource(R.string.home_carbs_on_board, grams ?: stringResource(R.string.home_unknown))),
        value = RowValue("%d".format(Locale.getDefault(), required), unit, stringResource(R.string.home_required)),
        place = Place(), minHeight = DOSE_ROW, width = width, onClick = open, tone = RowTone.ACT
    )
}

@Composable
private fun LoopRow(loop: LoopState, basal: Basal, width: Dp, callbacks: HomeCallbacks) {
    val label = stringResource(loop.mode.label)
    val suggestion = loop.suggestion
    if (suggestion != null) return ListRow(
        name = RowName(loop.mode.icon, label, stringResource(R.string.home_review)),
        value = suggested(suggestion, basal),
        place = Place(), minHeight = STATE_ROW, width = width, onClick = { callbacks.onOpen(HomeDestination.LOOP_SUGGESTION) }, tone = RowTone.OFFER
    )
    val lastRun = loop.lastRun
    val detail = when {
        !loop.pumpReady           -> stringResource(R.string.home_off_short_pump_not_ready)
        lastRun is LastRun.Late   -> ageText(lastRun.minutesAgo)
        lastRun == LastRun.NotYet -> stringResource(R.string.home_loop_not_run_yet)
        else                      -> loop.minutesLeft?.let { timeLeft(it) }
    }
    ListRow(
        name = RowName(
            icon = if (loop.pumpReady || loop.mode.stopped) loop.mode.icon else Icons.Filled.Error,
            label = label,
            detail = detail,
            iconTint = if (loop.needsAttention) clinicalColors.warning else null
        ),
        value = basalValue(basal.takeIf { loop.pumpReady } ?: Basal.Unknown),
        place = Place(), minHeight = STATE_ROW, width = width, onClick = { callbacks.onOpen(HomeDestination.LOOP_MODE) }
    )
}

@Composable
private fun basalValue(basal: Basal): RowValue {
    val note = stringResource(R.string.home_basal)
    return when (basal) {
        Basal.Unknown -> RowValue(stringResource(R.string.home_unknown), note = note)
        Basal.Zero    -> RowValue("0", "%", note, Icons.Filled.VerticalAlignBottom)
        is Basal.Rate -> RowValue(
            value = units(basal.unitsPerHour),
            unit = UNITS_PER_HOUR,
            note = note,
            sign = when (basal.change) {
                BasalChange.INCREASED -> Icons.Filled.ArrowUpward
                BasalChange.REDUCED   -> Icons.Filled.ArrowDownward
                null                  -> null
            }
        )
    }
}

@Composable
private fun suggested(suggestion: Suggestion, basal: Basal): RowValue = when (suggestion) {
    Suggestion.EndTemporaryBasal -> RowValue("", stringResource(R.string.home_suggested_end))
    Suggestion.Other             -> RowValue("", stringResource(R.string.home_suggested_other))

    is Suggestion.Rate           -> {
        val from = if (basal is Basal.Rate) basal.unitsPerHour else if (basal == Basal.Zero) 0.0 else null
        RowValue(listOfNotNull(from, suggestion.unitsPerHour).joinToString(" → ") { units(it) }, UNITS_PER_HOUR, shortDuration(suggestion.minutes))
    }
}

@Composable
private fun TargetRow(target: Target, width: Dp, callbacks: HomeCallbacks) {
    val source = target.source
    val temporary = source as? TargetSource.Temporary
    val label = when {
        source == TargetSource.Loop -> stringResource(R.string.home_target_by_loop)
        temporary == null           -> stringResource(R.string.home_target)
        temporary.scene != null     -> stringResource(R.string.home_target_by_scene, stringResource(temporary.reason))
        else                        -> stringResource(R.string.home_target_temporary, stringResource(temporary.reason))
    }
    ListRow(
        name = RowName(HomeIcons.Target, label, temporary?.timeLeft?.let { timeLeft(it.minutes) }),
        value = RowValue(target.value ?: stringResource(R.string.home_unknown)),
        place = Place(), minHeight = STATE_ROW, width = width, onClick = { callbacks.onOpen(HomeDestination.TEMP_TARGETS) }
    )
}

@Composable
private fun ProfileAndSupplies(profile: ProfileState, supplies: List<Supply>, width: Dp, callbacks: HomeCallbacks) {
    val due = supplies.filter { it.level != SupplyLevel.OK }
    val shown = due.firstOrNull() ?: supplies.firstOrNull { it.kind == SupplyKind.RESERVOIR }
    val colors = clinicalColors
    val mark = due.firstOrNull()?.let {
        val critical = it.level == SupplyLevel.CRITICAL
        RowMark(if (critical) Icons.Filled.Report else Icons.Outlined.WarningAmber, if (critical) colors.low else colors.warning, due.size)
    }
    // "148 U" comes as one text; the unit is set as everywhere else.
    val parts = (shown?.supplyValue() ?: stringResource(R.string.home_unknown)).split(' ', limit = 2)
    SplitRow(
        place = Place(bottom = true),
        minHeight = STATE_ROW,
        width = width,
        name = when (profile) {
            ProfileState.None      -> RowName(Icons.Filled.Report, stringResource(R.string.home_no_profile), stringResource(R.string.home_choose))
            ProfileState.Unknown   -> RowName(HomeIcons.Profile, stringResource(R.string.home_unknown))
            is ProfileState.Active -> RowName(HomeIcons.Profile, profile.name, profile.takeIf { it.changed }?.let { changeText(it) })
        },
        onName = { callbacks.onOpen(HomeDestination.PROFILES) },
        value = RowValue(parts[0], parts.getOrNull(1), stringResource((shown?.kind ?: SupplyKind.RESERVOIR).label), mark = mark),
        onValue = { callbacks.onOpen(HomeDestination.SUPPLIES) },
        nameTone = if (profile == ProfileState.None) RowTone.ACT else RowTone.REST
    )
}

@Composable
private fun changeText(profile: ProfileState.Active): String = listOfNotNull(
    if (profile.percent != 100 || profile.shiftHours == 0) stringResource(R.string.home_percent, profile.percent) else null,
    if (profile.shiftHours != 0) stringResource(R.string.home_hours_shift, profile.shiftHours) else null,
    profile.minutesLeft?.let { timeLeft(it) }
).joinToString(", ")

@Composable
private fun timeLeft(minutes: Int) = stringResource(R.string.home_a11y_time_left, shortDuration(minutes))

@Composable
internal fun shortDuration(minutes: Int): String = when {
    minutes < 60                            -> stringResource(R.string.home_duration_minutes, minutes)
    minutes >= 48 * 60                      -> stringResource(R.string.home_duration_days, minutes / (24 * 60))
    minutes >= 10 * 60 || minutes % 60 == 0 -> stringResource(R.string.home_duration_hours, minutes / 60)
    else                                    -> stringResource(R.string.home_duration_hours_minutes, minutes / 60, minutes % 60)
}

private val LoopMode.icon: ImageVector
    get() = when (this) {
        LoopMode.CLOSED                    -> Icons.Filled.RadioButtonChecked
        LoopMode.LOW_SUSPEND               -> HomeIcons.LowSuspend
        LoopMode.OPEN                      -> HomeIcons.OpenLoop
        LoopMode.DISABLED                  -> HomeIcons.LoopDisabled
        LoopMode.SUPER_BOLUS               -> HomeIcons.SuperBolus
        LoopMode.DISCONNECTED              -> Icons.Filled.LinkOff

        LoopMode.SUSPENDED_BY_USER,
        LoopMode.SUSPENDED_BY_PUMP,
        LoopMode.SUSPENDED_BY_CLOCK_CHANGE -> Icons.Filled.PauseCircle

        LoopMode.UNKNOWN                   -> Icons.AutoMirrored.Outlined.HelpOutline
    }

private const val UNITS_PER_HOUR = "U/h"
private val NARROW = 350.dp
