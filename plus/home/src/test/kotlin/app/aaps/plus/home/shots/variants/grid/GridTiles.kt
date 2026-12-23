package app.aaps.plus.home.shots.variants.grid

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Person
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
import app.aaps.plus.home.units
import app.aaps.plus.home.valueText
import java.util.Locale

/** The six tiles, always all of them and always in this order, so that nothing on the screen moves. */
@Composable
internal fun tilesOf(state: HomeState, callbacks: HomeCallbacks): List<Tile> = listOf(
    insulinTile(state, onClick = { callbacks.onOpen(HomeDestination.INSULIN) }, onBolus = { callbacks.onUse(EntryTarget.InsulinOnBoard) }),
    carbsTile(state) { callbacks.onOpen(HomeDestination.CARBS) },
    targetTile(state.therapy.target) { callbacks.onOpen(HomeDestination.TEMP_TARGETS) },
    loopTile(state.therapy.loop, state.therapy.basal) { callbacks.onOpen(if (state.therapy.loop.suggestion != null) HomeDestination.LOOP_SUGGESTION else HomeDestination.LOOP_MODE) },
    profileTile(state.therapy.profile) { callbacks.onOpen(HomeDestination.PROFILES) },
    suppliesTile(state.therapy.supplies) { callbacks.onOpen(HomeDestination.SUPPLIES) }
)

/** The tile opens Insulin also while the loop gives a bolus. Then its mark shows how far that is, and opens Stop. */
@Composable
private fun insulinTile(state: HomeState, onClick: () -> Unit, onBolus: () -> Unit): Tile {
    val automatic = state.automaticBolus?.takeUnless { it is AutomaticBolus.Ended }
    val recordOnly = state.availabilityOf(HomeAction.INSULIN) == Availability.RecordOnly
    return Tile(
        name = when {
            automatic != null -> "On board"
            recordOnly        -> stringResource(R.string.home_log_insulin)
            else              -> stringResource(R.string.home_lane_iob)
        },
        detail = when {
            automatic != null -> automatic.amount?.let { "auto ${units(it)} U" } ?: "auto bolus"
            else              -> null
        },
        value = state.insulinOnBoard?.let(::units) ?: stringResource(R.string.home_unknown),
        unit = listOfNotNull(
            stringResource(R.string.home_unit_insulin).takeIf { state.insulinOnBoard != null },
            stringResource(R.string.home_on_board).takeIf { recordOnly && automatic == null }
        ).joinToString(" ").ifEmpty { null },
        mark = when {
            automatic != null -> TileMark.Running(automatic.share, Icons.Filled.Stop, stringResource(R.string.home_a11y_automatic_bolus_details), onBolus)
            recordOnly        -> TileMark.Shape(Icons.Outlined.EditNote)
            else              -> TileMark.Add
        },
        onClick = onClick
    )
}

private val AutomaticBolus.share: Float
    get() = if (this is AutomaticBolus.Running && amount > 0) (given / amount).toFloat().coerceIn(0f, 1f) else 0f

@Composable
private fun carbsTile(state: HomeState, onClick: () -> Unit): Tile {
    val gram = stringResource(R.string.home_unit_carbs)
    val onBoard = state.carbs.onBoard?.let { "%.0f".format(Locale.getDefault(), it) }
    val required = state.carbs.required
    val unknown = stringResource(R.string.home_unknown)
    return Tile(
        name = stringResource(R.string.home_lane_cob),
        detail = if (required == null) null else onBoard?.let { "$it $gram" } ?: unknown,
        value = required?.toString() ?: onBoard ?: unknown,
        unit = if (required != null) "$gram ${stringResource(R.string.home_required)}" else gram.takeIf { onBoard != null },
        mark = TileMark.Add,
        asks = if (required != null) TileAsks.ACTION else TileAsks.NOTHING,
        onClick = onClick
    )
}

@Composable
private fun targetTile(target: Target, onClick: () -> Unit): Tile {
    val source = target.source
    val left = (source as? TargetSource.Temporary)?.timeLeft
    return Tile(
        name = when (source) {
            TargetSource.Profile      -> stringResource(R.string.home_target)
            TargetSource.Loop         -> stringResource(R.string.home_target_by_loop)
            is TargetSource.Temporary -> stringResource(R.string.home_target_temporary, stringResource(source.reason))
        },
        detail = left?.let { duration(it.minutes) },
        value = target.value ?: stringResource(R.string.home_unknown),
        mark = if (left != null) TileMark.Running(left.share, HomeIcons.Target) else TileMark.Shape(HomeIcons.Target),
        onClick = onClick
    )
}

@Composable
private fun loopTile(loop: LoopState, basal: Basal, onClick: () -> Unit): Tile {
    val suggestion = loop.suggestion
    val rate = stringResource(R.string.home_basal_rate, "").trim()
    val unknown = stringResource(R.string.home_unknown)
    val lastRun = loop.lastRun
    val tile = Tile(
        asks = if (suggestion != null) TileAsks.REVIEW else TileAsks.NOTHING,
        name = stringResource(loop.mode.label),
        detail = when (lastRun) {
            is LastRun.Late -> ageText(lastRun.minutesAgo)
            LastRun.NotYet  -> stringResource(R.string.home_loop_not_run_yet)
            null            -> loop.minutesLeft?.let { duration(it) }
        },
        value = unknown,
        mark = when {
            !loop.pumpReady && !loop.mode.stopped -> TileMark.Shape(Icons.Filled.Error, TileAlert.WARNING)
            else                                  -> TileMark.Shape(loop.mode.icon, TileAlert.WARNING.takeIf { loop.needsAttention })
        },
        onClick = onClick
    )
    return when {
        suggestion is Suggestion.Rate -> tile.copy(name = "${tile.name} suggests", detail = null, value = units(suggestion.unitsPerHour), unit = "$rate, ${duration(suggestion.minutes)}")
        suggestion != null            -> tile.copy(value = stringResource(if (suggestion == Suggestion.EndTemporaryBasal) R.string.home_suggested_end else R.string.home_suggested_other))
        !loop.pumpReady               -> tile.copy(value = stringResource(R.string.home_off_short_pump_not_ready))
        basal is Basal.Rate           -> tile.copy(
            value = units(basal.unitsPerHour), unit = rate, change = when (basal.change) {
                BasalChange.INCREASED -> Icons.Filled.ArrowUpward
                BasalChange.REDUCED   -> Icons.Filled.ArrowDownward
                null                  -> null
            }
        )

        basal == Basal.Zero           -> tile.copy(value = "0", unit = rate, change = Icons.Filled.VerticalAlignBottom)
        else                          -> tile
    }
}

private val LoopMode.icon: ImageVector
    get() = when (this) {
        LoopMode.CLOSED                    -> Icons.Outlined.Autorenew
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

@Composable
private fun profileTile(profile: ProfileState, onClick: () -> Unit): Tile {
    val shape = TileMark.Shape(Icons.Outlined.Person)
    val name = stringResource(R.string.home_profile)
    return when (profile) {
        ProfileState.Unknown   -> Tile(name, stringResource(R.string.home_unknown), shape, onClick = onClick)
        ProfileState.None      -> Tile(stringResource(R.string.home_no_profile), stringResource(R.string.home_choose), TileMark.Shape(Icons.Filled.Report), asks = TileAsks.ACTION, onClick = onClick)

        is ProfileState.Active -> {
            val percent = stringResource(R.string.home_percent, profile.percent).takeIf { profile.percent != 100 || profile.shiftHours == 0 }
            val shift = profile.shiftHours.takeIf { it != 0 }?.let { stringResource(R.string.home_hours_shift, it) }
            if (profile.changed) Tile(profile.name, listOfNotNull(percent, shift).joinToString(", "), shape, profile.minutesLeft?.let { duration(it) }, onClick = onClick)
            else Tile(name, profile.name, shape, onClick = onClick)
        }
    }
}

/** Shows the reservoir while all is well, otherwise the worst item and how many more there are. */
@Composable
private fun suppliesTile(supplies: List<Supply>, onClick: () -> Unit): Tile {
    val due = supplies.filter { it.level != SupplyLevel.OK }
    val worst = due.firstOrNull()
    val shown = worst ?: supplies.firstOrNull { it.kind == SupplyKind.RESERVOIR }
    val text = shown?.valueText() ?: stringResource(R.string.home_unknown)
    val amount = text.split(' ')
    return Tile(
        name = stringResource((shown?.kind ?: SupplyKind.RESERVOIR).label),
        detail = if (due.size > 1) "${due.size - 1} more" else null,
        value = amount.first(),
        unit = amount.getOrNull(1),
        mark = when (worst?.level) {
            SupplyLevel.CRITICAL -> TileMark.Shape(Icons.Filled.Report, TileAlert.CRITICAL)
            SupplyLevel.WARNING  -> TileMark.Shape(Icons.Outlined.WarningAmber, TileAlert.WARNING)
            else                 -> TileMark.Shape(HomeIcons.Reservoir)
        },
        onClick = onClick
    )
}

/** Whole hours from 10 hours on, whole days from 2 days on. */
@Composable
internal fun duration(minutes: Int): String = when {
    minutes < 60                            -> stringResource(R.string.home_duration_minutes, minutes)
    minutes >= 48 * 60                      -> stringResource(R.string.home_duration_days, minutes / (24 * 60))
    minutes >= 10 * 60 || minutes % 60 == 0 -> stringResource(R.string.home_duration_hours, minutes / 60)
    else                                    -> stringResource(R.string.home_duration_hours_minutes, minutes / 60, minutes % 60)
}
