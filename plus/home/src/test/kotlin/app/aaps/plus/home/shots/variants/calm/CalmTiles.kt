package app.aaps.plus.home.shots.variants.calm

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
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
import app.aaps.plus.home.ProfileState
import app.aaps.plus.home.R
import app.aaps.plus.home.Suggestion
import app.aaps.plus.home.Supply
import app.aaps.plus.home.SupplyKind
import app.aaps.plus.home.SupplyLevel
import app.aaps.plus.home.Target
import app.aaps.plus.home.TargetSource
import app.aaps.plus.home.ageText
import app.aaps.plus.home.shots.variants.grid.TileAlert
import app.aaps.plus.home.shots.variants.grid.TileAsks
import app.aaps.plus.home.shots.variants.grid.duration
import app.aaps.plus.home.units
import app.aaps.plus.home.valueText
import java.util.Locale

/** Insulin, carbs, target and loop: what changes through the day. */
@Composable
internal fun therapyTiles(state: HomeState, callbacks: HomeCallbacks): List<CalmTile> = listOf(
    insulinTile(state, onClick = { callbacks.onOpen(HomeDestination.INSULIN) }, onBolus = { callbacks.onUse(EntryTarget.InsulinOnBoard) }),
    carbsTile(state) { callbacks.onOpen(HomeDestination.CARBS) },
    targetTile(state.therapy.target) { callbacks.onOpen(HomeDestination.TEMP_TARGETS) },
    loopTile(state.therapy.loop, state.therapy.basal) { callbacks.onOpen(if (state.therapy.loop.suggestion != null) HomeDestination.LOOP_SUGGESTION else HomeDestination.LOOP_MODE) }
)

/** Profile and supplies: what stays the same for days. */
@Composable
internal fun setupTiles(state: HomeState, callbacks: HomeCallbacks): List<CalmTile> = listOf(
    profileTile(state.therapy.profile) { callbacks.onOpen(HomeDestination.PROFILES) },
    suppliesTile(state.therapy.supplies) { callbacks.onOpen(HomeDestination.SUPPLIES) }
)

/** The tile opens Insulin also while the loop gives a bolus. Then its mark shows how far that is, and opens the details. */
@Composable
private fun insulinTile(state: HomeState, onClick: () -> Unit, onBolus: () -> Unit): CalmTile {
    val automatic = state.automaticBolus?.takeUnless { it is AutomaticBolus.Ended }
    val recordOnly = state.availabilityOf(HomeAction.INSULIN) == Availability.RecordOnly
    val unit = stringResource(R.string.home_unit_insulin).takeIf { state.insulinOnBoard != null }
    return CalmTile(
        name = stringResource(R.string.home_lane_iob),
        value = state.insulinOnBoard?.let(::units) ?: stringResource(R.string.home_unknown),
        unit = if (automatic == null) unit else listOfNotNull(unit, automatic.amount?.let { "· auto ${units(it)} U" } ?: "· auto").joinToString(" "),
        shorterUnits = if (automatic == null) emptyList() else listOfNotNull(unit?.let { unit -> automatic.amount?.let { "$unit · auto ${units(it)}" } }, unit?.let { "$it · auto" }, unit),
        mark = when {
            automatic != null -> CalmMark.Progress(automatic.share, HomeIcons.Syringe, stringResource(R.string.home_a11y_automatic_bolus_details), onBolus)
            recordOnly        -> CalmMark.Words(stringResource(R.string.home_log_insulin))
            else              -> CalmMark.Add
        },
        onClick = onClick
    )
}

private val AutomaticBolus.share: Float
    get() = if (this is AutomaticBolus.Running && amount > 0) (given / amount).toFloat().coerceIn(0f, 1f) else 0f

@Composable
private fun carbsTile(state: HomeState, onClick: () -> Unit): CalmTile {
    val gram = stringResource(R.string.home_unit_carbs)
    val onBoard = state.carbs.onBoard?.let { "%.0f".format(Locale.getDefault(), it) }
    val required = state.carbs.required
    val unknown = stringResource(R.string.home_unknown)
    return CalmTile(
        name = stringResource(R.string.home_lane_cob),
        detail = if (required == null) null else onBoard?.let { "$it $gram" } ?: unknown,
        value = required?.toString() ?: onBoard ?: unknown,
        unit = if (required != null) "$gram ${stringResource(R.string.home_required)}" else gram.takeIf { onBoard != null },
        mark = CalmMark.Add,
        asks = if (required != null) TileAsks.ACTION else TileAsks.NOTHING,
        onClick = onClick
    )
}

@Composable
private fun targetTile(target: Target, onClick: () -> Unit): CalmTile {
    val source = target.source
    val left = (source as? TargetSource.Temporary)?.timeLeft
    return CalmTile(
        name = when (source) {
            TargetSource.Profile      -> stringResource(R.string.home_target)
            TargetSource.Loop         -> stringResource(R.string.home_target_by_loop)
            is TargetSource.Temporary -> stringResource(R.string.home_target_temporary, stringResource(source.reason))
        },
        detail = left?.let { duration(it.minutes) },
        value = target.value ?: stringResource(R.string.home_unknown),
        mark = left?.let { CalmMark.Progress(it.share, HomeIcons.Target) },
        onClick = onClick
    )
}

@Composable
private fun loopTile(loop: LoopState, basal: Basal, onClick: () -> Unit): CalmTile {
    val suggestion = loop.suggestion
    val rate = stringResource(R.string.home_basal_rate, "").trim()
    val run = when (val last = loop.lastRun) {
        is LastRun.Late -> ageText(last.minutesAgo)
        LastRun.NotYet  -> stringResource(R.string.home_loop_not_run_yet)
        null            -> null
    }
    val pumpFails = !loop.pumpReady && !loop.mode.stopped
    val name = if (loop.mode == LoopMode.LOW_SUSPEND) "Low glucose suspend" else stringResource(loop.mode.label)
    val tile = CalmTile(
        name = name,
        shortName = if (loop.mode == LoopMode.LOW_SUSPEND) stringResource(loop.mode.label) else name.removeSuffix(" loop"),
        detail = run ?: loop.minutesLeft?.let { duration(it) },
        shortDetail = run ?: loop.minutesLeft?.let { duration(if (it < 60) it else it - it % 60) },
        value = stringResource(R.string.home_unknown),
        unit = "$rate basal",
        state = if (pumpFails) Icons.Filled.Error else loop.mode.icon,
        alert = TileAlert.WARNING.takeIf { loop.needsAttention },
        asks = if (suggestion != null) TileAsks.REVIEW else TileAsks.NOTHING,
        onClick = onClick
    )
    return when {
        suggestion is Suggestion.Rate -> tile.copy(name = "$name suggests", shortName = "Loop suggests", detail = null, shortDetail = null, value = units(suggestion.unitsPerHour), unit = "$rate basal, ${duration(suggestion.minutes)}", shorterUnits = listOf("$rate, ${duration(suggestion.minutes)}"))
        suggestion != null            -> tile.copy(value = stringResource(if (suggestion == Suggestion.EndTemporaryBasal) R.string.home_suggested_end else R.string.home_suggested_other), unit = null)
        !loop.pumpReady               -> tile.copy(value = stringResource(R.string.home_off_short_pump_not_ready), unit = null)
        basal is Basal.Rate           -> tile.copy(
            value = units(basal.unitsPerHour), change = when (basal.change) {
                BasalChange.INCREASED -> Icons.Filled.ArrowUpward
                BasalChange.REDUCED   -> Icons.Filled.ArrowDownward
                null                  -> null
            }
        )

        basal == Basal.Zero           -> tile.copy(value = "0", change = Icons.Filled.VerticalAlignBottom)
        else                          -> tile
    }
}

/** The icons home has. */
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

/** The name keeps its place when the profile is changed. It may be cut, the percentage never. */
@Composable
private fun profileTile(profile: ProfileState, onClick: () -> Unit): CalmTile {
    val name = stringResource(R.string.home_profile)
    return when (profile) {
        ProfileState.Unknown   -> CalmTile(name, stringResource(R.string.home_unknown), onClick = onClick)
        ProfileState.None      -> CalmTile(stringResource(R.string.home_no_profile), stringResource(R.string.home_choose_profile), state = Icons.Filled.Report, asks = TileAsks.ACTION, onClick = onClick)

        is ProfileState.Active -> {
            val percent = stringResource(R.string.home_percent, profile.percent).takeIf { profile.changed && (profile.percent != 100 || profile.shiftHours == 0) }
            val shift = profile.shiftHours.takeIf { it != 0 }?.let { stringResource(R.string.home_hours_shift, it) }
            CalmTile(name, profile.name, detail = profile.minutesLeft?.let { duration(it) }, unit = listOfNotNull(percent, shift).joinToString(", ").ifEmpty { null }, isName = true, onClick = onClick)
        }
    }
}

/** Shows the reservoir while all is well, otherwise the worst item and how many more there are. */
@Composable
private fun suppliesTile(supplies: List<Supply>, onClick: () -> Unit): CalmTile {
    val due = supplies.filter { it.level != SupplyLevel.OK }
    val worst = due.firstOrNull()
    val shown = worst ?: supplies.firstOrNull { it.kind == SupplyKind.RESERVOIR }
    val amount = (shown?.valueText() ?: stringResource(R.string.home_unknown)).split(' ')
    return CalmTile(
        name = stringResource((shown?.kind ?: SupplyKind.RESERVOIR).label),
        detail = if (due.size > 1) "${due.size - 1} more" else null,
        value = amount.first(),
        unit = amount.getOrNull(1),
        state = when (worst?.level) {
            SupplyLevel.CRITICAL -> Icons.Filled.Report
            SupplyLevel.WARNING  -> Icons.Outlined.WarningAmber
            else                 -> null
        },
        alert = when (worst?.level) {
            SupplyLevel.CRITICAL -> TileAlert.CRITICAL
            SupplyLevel.WARNING  -> TileAlert.WARNING
            else                 -> null
        },
        onClick = onClick
    )
}
