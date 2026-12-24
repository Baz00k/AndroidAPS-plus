package app.aaps.plus.home.shots.variants.review

import app.aaps.plus.home.*
import app.aaps.plus.home.Target
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import java.util.Locale

/** Six equal tiles in two columns, or in one at big text. */
@Composable
internal fun ReviewTiles(look: ReviewLook, state: HomeState, onAction: (HomeAction) -> Unit, onInsulinOnBoard: () -> Unit, onOpen: (HomeDestination) -> Unit, modifier: Modifier = Modifier) {
    val tiles = listOf(
        insulinTile(state, { onAction(HomeAction.INSULIN) }, onInsulinOnBoard),
        carbsTile(look, state.carbs) { onAction(HomeAction.CARBS) },
        targetTile(look, state.therapy.target) { onOpen(HomeDestination.TEMP_TARGETS) },
        loopTile(state.therapy.loop, state.therapy.basal, onOpen).let { if (look.calm) it.calm(state) else it },
        profileTile(state.therapy.profile) { onOpen(HomeDestination.PROFILES) },
        suppliesTile(look, state.therapy.supplies) { onOpen(HomeDestination.SUPPLIES) }
    )
    Column(modifier, verticalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
        for (row in tiles.chunked(if (isBigText) 1 else 2)) Row(horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
            for (tile in row) Tile(tile, Modifier.weight(1f))
        }
    }
}

/** Opens Insulin, also while the loop gives a bolus. Then its mark is a second button, for the details and Stop. */
@Composable
private fun insulinTile(state: HomeState, onClick: () -> Unit, onDetails: () -> Unit): Tile {
    val automatic = state.automaticBolus?.takeUnless { it is AutomaticBolus.Ended }
    val recordOnly = state.availabilityOf(HomeAction.INSULIN) == Availability.RecordOnly
    val amount = state.insulinOnBoard?.let(::units)
    val button = stringResource(if (recordOnly) R.string.home_log_insulin else R.string.home_insulin)
    val unit = stringResource(R.string.home_unit_insulin).takeIf { amount != null }
    return Tile(
        names = listOf(TileName(stringResource(R.string.home_entry_insulin_on_board))),
        value = amount ?: stringResource(R.string.home_unknown),
        units = if (automatic == null) listOfNotNull(unit) else automatic.tileTexts().map { listOfNotNull(unit, it).joinToString(" · ") },
        mark = when {
            automatic != null -> TileMark.Progress(automatic.share, HomeIcons.Syringe, TileButton(automatic.spoken(), onDetails))
            recordOnly        -> TileMark.Words(button)
            else              -> TileMark.Add
        },
        spoken = amount?.let { stringResource(R.string.home_a11y_insulin_on_board, it) } ?: stringResource(R.string.home_a11y_insulin_unknown),
        spokenButton = button,
        action = if (recordOnly) R.string.home_a11y_log_insulin else R.string.home_a11y_give_insulin,
        onClick = onClick
    )
}

/** From the one that says most to the shortest. */
@Composable
private fun AutomaticBolus.tileTexts(): List<String> {
    val units = amount?.let(::units)
    val given = listOfNotNull(
        units?.let { stringResource(R.string.home_tile_automatic_bolus, it) },
        units?.let { stringResource(R.string.home_tile_automatic_bolus_short, it) },
        stringResource(R.string.home_tile_automatic)
    )
    return when (this) {
        is AutomaticBolus.StopSent        -> listOf(stringResource(R.string.home_tile_stop_sent))
        is AutomaticBolus.ProgressUnknown -> listOf(stringResource(R.string.home_tile_progress_unknown)) + given
        else                              -> given
    }
}

@Composable
private fun AutomaticBolus.spoken(): String = listOfNotNull(
    amount?.let { stringResource(R.string.home_automatic_bolus_units, units(it)) } ?: stringResource(R.string.home_automatic_bolus),
    spokenState(),
    stringResource(R.string.home_a11y_automatic_bolus_details)
).joinToString(". ")

@Composable
private fun carbsTile(look: ReviewLook, carbs: Carbs, onClick: () -> Unit): Tile {
    val unknown = stringResource(R.string.home_unknown)
    val onBoard = carbs.onBoard?.let { "%.0f".format(Locale.getDefault(), it) }
    val spokenOnBoard = onBoard?.let { stringResource(R.string.home_a11y_carbs_on_board, it) } ?: stringResource(R.string.home_a11y_carbs_unknown)
    val name = stringResource(R.string.home_lane_cob)
    val tile = Tile(
        names = listOf(TileName(name)),
        value = onBoard ?: unknown,
        units = if (onBoard == null) emptyList() else listOf(stringResource(R.string.home_unit_carbs)),
        mark = TileMark.Add,
        spoken = spokenOnBoard,
        spokenButton = stringResource(R.string.home_carbs),
        action = R.string.home_a11y_enter_carbs,
        onClick = onClick
    )
    val required = carbs.required ?: return tile
    if (look.carbsFirst) return tile.copy(
        names = listOf(TileName("Carbs required")),
        value = "%d".format(Locale.getDefault(), required),
        units = listOf("g · ${onBoard ?: unknown} on board", "g"),
        asks = TileAsks.ACTION
    )
    return tile.copy(
        names = listOf(TileName(name, onBoard?.let { stringResource(R.string.home_graph_grams, it) } ?: unknown)),
        value = "%d".format(Locale.getDefault(), required),
        units = listOf(stringResource(R.string.home_unit_carbs_required)),
        asks = TileAsks.ACTION,
        spoken = stringResource(R.string.home_a11y_carbs_required, required) + ", " + spokenOnBoard
    )
}

@Composable
private fun targetTile(look: ReviewLook, target: Target, onClick: () -> Unit): Tile {
    val source = target.source
    val left = (source as? TargetSource.Temporary)?.timeLeft
    val names = when (source) {
        TargetSource.Profile      -> listOf(stringResource(R.string.home_target))
        TargetSource.Loop         -> listOf(stringResource(R.string.home_target_by_loop))
        is TargetSource.Temporary -> stringResource(source.reason).let { listOf(stringResource(R.string.home_target_temporary, it), it) }
    }
    val duration = left?.let { shortDuration(it.minutes) }
    return Tile(
        names = names.map { TileName(it, duration) },
        value = target.value ?: stringResource(R.string.home_unknown),
        mark = if (look.calm) null else left?.let { TileMark.Progress(it.share, HomeIcons.Target) },
        // Without an icon this only gives the name the strong ink.
        alert = SupplyLevel.WARNING.takeIf { look.calm && source is TargetSource.Temporary },
        spoken = spokenTarget(target),
        action = R.string.home_a11y_change_target,
        onClick = onClick
    )
}

@Composable
private fun loopTile(loop: LoopState, basal: Basal, onOpen: (HomeDestination) -> Unit): Tile {
    val name = stringResource(loop.mode.label)
    val shortName = stringResource(loop.mode.short)
    // The time of the last run never gives way. At last the icon alone tells the mode.
    val withRun = listOf(name, shortName, stringResource(R.string.home_loop))
    val names = when (loop.lastRun) {
        is LastRun.Late -> ageText(loop.lastRun.minutesAgo).let { run -> withRun.map { TileName(it, run) } }
        LastRun.NotYet  -> stringResource(R.string.home_loop_not_run_yet).let { run -> withRun.map { TileName(it, run) } }
        null            -> {
            val left = loop.minutesLeft?.let { shortDuration(it) }
            // Where even the smallest text is too long, the minutes beside the hours go.
            val hours = loop.minutesLeft?.let { if (it < 60) left else stringResource(R.string.home_duration_hours, it / 60) }
            listOf(TileName(name, left), TileName(name, hours), TileName(shortName, hours)).distinct()
        }
    }
    val tile = Tile(
        names = names,
        value = stringResource(R.string.home_unknown),
        units = listOf(stringResource(R.string.home_unit_basal)),
        state = if (loop.pumpReady || loop.mode.stopped) loop.mode.icon else Icons.Filled.Error,
        alert = SupplyLevel.WARNING.takeIf { loop.needsAttention },
        spoken = spokenLoop(loop, basal),
        action = R.string.home_a11y_change_loop_mode,
        onClick = { onOpen(HomeDestination.LOOP_MODE) }
    )
    if (loop.suggestion != null) return suggestionTile(tile, loop.suggestion) { onOpen(HomeDestination.LOOP_SUGGESTION) }
    return when {
        !loop.pumpReady     -> tile.copy(value = stringResource(R.string.home_off_short_pump_not_ready), units = emptyList(), words = true)
        basal is Basal.Rate -> tile.copy(value = units(basal.unitsPerHour), change = basal.change?.icon)
        basal == Basal.Zero -> tile.copy(value = "0", change = Icons.Filled.VerticalAlignBottom)
        else                -> tile
    }
}

@Composable
private fun suggestionTile(tile: Tile, suggestion: Suggestion, onClick: () -> Unit): Tile {
    val asking = tile.copy(
        names = listOf(TileName(stringResource(R.string.home_loop_suggests)), TileName(stringResource(R.string.home_loop_suggests_short))),
        asks = TileAsks.REVIEW,
        action = R.string.home_a11y_review_suggestion,
        onClick = onClick
    )
    return when (suggestion) {
        is Suggestion.Rate           -> {
            val duration = shortDuration(suggestion.minutes)
            asking.copy(value = units(suggestion.unitsPerHour), units = listOf(stringResource(R.string.home_unit_basal_for, duration), stringResource(R.string.home_unit_rate_for, duration)))
        }

        Suggestion.EndTemporaryBasal -> asking.copy(value = stringResource(R.string.home_suggested_end), units = emptyList(), words = true)
        Suggestion.Other             -> asking.copy(value = stringResource(R.string.home_suggested_other), units = emptyList(), words = true)
    }
}

/** A long name of a profile is cut, the percentage never. */
@Composable
private fun profileTile(profile: ProfileState, onClick: () -> Unit): Tile {
    val tile = Tile(
        names = listOf(TileName(stringResource(R.string.home_profile), (profile as? ProfileState.Active)?.minutesLeft?.let { shortDuration(it) })),
        value = stringResource(R.string.home_unknown),
        words = true,
        spoken = spokenProfile(profile),
        action = R.string.home_a11y_change_profile,
        onClick = onClick
    )
    return when (profile) {
        ProfileState.Unknown   -> tile
        ProfileState.None      -> tile.copy(
            names = listOf(TileName(stringResource(R.string.home_no_profile))),
            value = stringResource(R.string.home_choose_profile),
            state = Icons.Filled.Report,
            asks = TileAsks.ACTION
        )

        is ProfileState.Active -> tile.copy(value = profile.name, units = if (profile.changed) listOf(changeText(profile)) else emptyList())
    }
}

/** Shows the reservoir while all is well, otherwise the worst item and how many more there are. */
@Composable
private fun suppliesTile(look: ReviewLook, supplies: List<Supply>, onClick: () -> Unit): Tile {
    val due = supplies.filter { it.level != SupplyLevel.OK }
    val worst = due.firstOrNull()
    val reservoir = supplies.firstOrNull { it.kind == SupplyKind.RESERVOIR }
    val shown = worst ?: reservoir
    val text = shown?.valueText() ?: stringResource(R.string.home_unknown)
    // "148 U", but not "64%, 3d4h".
    val unit = text.substringAfterLast(' ', "").takeIf { end -> end.none { it.isDigit() } }.orEmpty()
    val spoken = if (due.isEmpty()) reservoir?.let { spokenSupply(it) } else due.map { spokenSupply(it) }.joinToString(", ")
    return Tile(
        names = listOf(TileName(stringResource((shown?.kind ?: SupplyKind.RESERVOIR).label), if (due.size > 1) stringResource(R.string.home_supplies_more, due.size - 1) else null)),
        value = text.removeSuffix(unit).trimEnd(),
        units = listOfNotNull(unit.ifEmpty { null }, "old".takeIf { look.age && shown != null && shown.kind != SupplyKind.RESERVOIR && "%" !in text }),
        words = unit.isEmpty(),
        state = worst?.level?.icon,
        alert = worst?.level,
        spoken = listOfNotNull(stringResource(R.string.home_supplies), spoken).joinToString(", "),
        action = R.string.home_a11y_see_supplies,
        onClick = onClick
    )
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

private val BasalChange.icon: ImageVector
    get() = when (this) {
        BasalChange.INCREASED -> Icons.Filled.ArrowUpward
        BasalChange.REDUCED   -> Icons.Filled.ArrowDownward
    }

@Composable
private fun suggestionText(suggestion: Suggestion, basal: Basal): String = when (suggestion) {
    Suggestion.EndTemporaryBasal -> stringResource(R.string.home_suggested_end)
    Suggestion.Other             -> stringResource(R.string.home_suggested_other)

    is Suggestion.Rate           -> {
        val from = when (basal) {
            Basal.Unknown -> null
            Basal.Zero    -> 0.0
            is Basal.Rate -> basal.unitsPerHour
        }
        val to = units(suggestion.unitsPerHour)
        val duration = shortDuration(suggestion.minutes)
        if (from == null) stringResource(R.string.home_suggested_rate, to, duration) else stringResource(R.string.home_suggested_change, units(from), to, duration)
    }
}

@Composable
private fun changeText(profile: ProfileState.Active): String = listOfNotNull(
    if (profile.percent != 100 || profile.shiftHours == 0) stringResource(R.string.home_percent, profile.percent) else null,
    if (profile.shiftHours != 0) stringResource(R.string.home_hours_shift, profile.shiftHours) else null
).joinToString(", ")

@Composable
private fun spokenLeft(minutes: Int) = stringResource(R.string.home_a11y_time_left, shortDuration(minutes))

@Composable
private fun spokenTarget(target: Target): String {
    val value = target.value ?: return stringResource(R.string.home_a11y_target_unknown)
    return when (val source = target.source) {
        TargetSource.Profile      -> stringResource(R.string.home_a11y_target, value)
        TargetSource.Loop         -> listOf(stringResource(R.string.home_a11y_target, value), stringResource(R.string.home_a11y_by_loop)).joinToString(", ")

        is TargetSource.Temporary -> listOfNotNull(
            stringResource(R.string.home_a11y_temp_target, value, stringResource(source.reason)),
            source.scene?.let { stringResource(R.string.home_a11y_by_scene, it) },
            source.timeLeft?.let { spokenLeft(it.minutes) }
        ).joinToString(", ")
    }
}

@Composable
private fun spokenLoop(loop: LoopState, basal: Basal): String = listOfNotNull(
    stringResource(loop.mode.spoken),
    loop.minutesLeft?.let { spokenLeft(it) },
    when (loop.lastRun) {
        is LastRun.Late -> stringResource(R.string.home_a11y_last_run, ageText(loop.lastRun.minutesAgo))
        LastRun.NotYet  -> stringResource(R.string.home_loop_not_run_yet)
        null            -> null
    },
    if (!loop.pumpReady) stringResource(R.string.home_off_short_pump_not_ready) else when (basal) {
        Basal.Unknown -> stringResource(R.string.home_a11y_basal_unknown)
        Basal.Zero    -> stringResource(R.string.home_a11y_basal_zero)
        is Basal.Rate -> stringResource(R.string.home_a11y_basal, units(basal.unitsPerHour))
    },
    when ((basal as? Basal.Rate)?.change) {
        BasalChange.INCREASED -> stringResource(R.string.home_a11y_basal_increased)
        BasalChange.REDUCED   -> stringResource(R.string.home_a11y_basal_reduced)
        null                  -> null
    },
    loop.suggestion?.let { stringResource(R.string.home_a11y_suggests, suggestionText(it, basal)) }
).joinToString(", ")

@Composable
private fun spokenProfile(profile: ProfileState): String = when (profile) {
    ProfileState.Unknown   -> stringResource(R.string.home_a11y_profile_unknown)
    ProfileState.None      -> stringResource(R.string.home_a11y_no_profile)

    is ProfileState.Active -> listOfNotNull(
        stringResource(R.string.home_a11y_profile, profile.name),
        if (profile.changed) changeText(profile) else null,
        profile.minutesLeft?.let { spokenLeft(it) }
    ).joinToString(", ")
}



/** An icon only where something is not as usual. */
private fun Tile.calm(state: HomeState): Tile {
    val usual = state.therapy.loop.mode == LoopMode.CLOSED && alert == null && asks == TileAsks.NOTHING
    return copy(state = this.state.takeUnless { usual }, change = change.takeUnless { state.therapy.basal == Basal.Zero })
}
