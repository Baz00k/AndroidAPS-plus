package app.aaps.plus.home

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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import java.util.Locale

/** Six equal tiles in [columns]. Two at big text are narrow: there only the short words keep the value large. [track] gets the place of those that can say the same as an alert. */
@Composable
internal fun HomeTiles(
    state: HomeState,
    onAction: (HomeAction) -> Unit,
    onInsulinOnBoard: () -> Unit,
    onOpen: (HomeDestination) -> Unit,
    modifier: Modifier = Modifier,
    columns: Int = if (isBigText) 1 else 2,
    track: (HomeCard) -> Modifier = { Modifier }
) {
    val short = isBigText && columns > 1
    val tiles = listOf(
        insulinTile(state, short, { onAction(HomeAction.INSULIN) }, onInsulinOnBoard),
        carbsTile(state.carbs) { onAction(HomeAction.CARBS) },
        targetTile(state.therapy.target, short, state.targetOpens, onOpen),
        loopTile(state.therapy.loop, state.therapy.basal, onOpen),
        profileTile(state.therapy.profile, state.profileOpens, onOpen),
        suppliesTile(state.therapy.supplies) { onOpen(HomeDestination.SUPPLIES) }
    )
    Column(modifier, verticalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
        for (row in tiles.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
            for (tile in row) Tile(tile, Modifier.weight(1f).then(tile.card?.let(track) ?: Modifier))
        }
    }
}

/** Opens Insulin, also while the loop gives a bolus. Then its mark is a second button, for the details and Stop. */
@Composable
private fun insulinTile(state: HomeState, short: Boolean, onClick: () -> Unit, onDetails: () -> Unit): Tile {
    val automatic = state.automaticBolus?.takeUnless { it is AutomaticBolus.Ended }
    val recordOnly = state.availabilityOf(HomeAction.INSULIN) == Availability.RecordOnly
    val amount = state.insulinOnBoard?.let(::units)
    val button = stringResource(if (recordOnly) R.string.home_log_insulin else R.string.home_insulin)
    val unit = stringResource(R.string.home_unit_insulin).takeIf { amount != null }
    return Tile(
        names = listOf(TileName(stringResource(R.string.home_entry_insulin_on_board))),
        value = amount ?: stringResource(R.string.home_unknown),
        units = if (automatic == null) listOfNotNull(unit) else automatic.tileTexts().shortest(short).map { listOfNotNull(unit, it).joinToString(" · ") },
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

private fun List<String>.shortest(only: Boolean) = if (only) takeLast(1) else this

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
private fun carbsTile(carbs: Carbs, onClick: () -> Unit): Tile {
    val unknown = stringResource(R.string.home_unknown)
    val onBoard = carbs.onBoard?.let { "%.0f".format(Locale.getDefault(), it) }
    val spokenOnBoard = onBoard?.let { stringResource(R.string.home_a11y_carbs_on_board, it) } ?: stringResource(R.string.home_a11y_carbs_unknown)
    val spokenLater = carbs.later?.let { stringResource(R.string.home_a11y_carbs_later, it) }
    val unit = if (onBoard == null) null else stringResource(R.string.home_unit_carbs)
    val later = carbs.later?.let { listOfNotNull(unit, stringResource(R.string.home_carbs_later, it)).joinToString(" · ", prefix = if (unit == null) "· " else "") }
    val tile = Tile(
        names = listOf(TileName(stringResource(R.string.home_lane_cob))),
        value = onBoard ?: unknown,
        units = listOfNotNull(later, unit.orEmpty()),
        mark = TileMark.Add,
        spoken = listOfNotNull(spokenOnBoard, spokenLater).joinToString(", "),
        spokenButton = stringResource(R.string.home_carbs),
        action = R.string.home_a11y_enter_carbs,
        onClick = onClick
    )
    val required = carbs.required ?: return tile
    // The value is what is missing. Under the name of what is on board it would read as eaten already.
    return tile.copy(
        names = listOf(TileName(stringResource(R.string.home_carbs_required))),
        value = "%d".format(Locale.getDefault(), required),
        units = listOf(stringResource(R.string.home_unit_carbs_on_board, onBoard ?: unknown), stringResource(R.string.home_unit_carbs)),
        asks = TileAsks.ACTION,
        spoken = listOfNotNull(stringResource(R.string.home_a11y_carbs_required, required), spokenOnBoard, spokenLater).joinToString(", ")
    )
}

@Composable
private fun targetTile(target: Target, short: Boolean, opens: HomeDestination, onOpen: (HomeDestination) -> Unit): Tile {
    val source = target.source
    val names = when (source) {
        TargetSource.Profile      -> listOf(stringResource(R.string.home_target))
        TargetSource.Loop         -> listOf(stringResource(R.string.home_target_by_loop))
        is TargetSource.Temporary -> stringResource(if (source.scene == null) source.reason else R.string.home_target_scene).let { listOf(stringResource(R.string.home_target_temporary, it), it) }
    }
    val duration = (source as? TargetSource.Temporary)?.minutesLeft?.let { shortDuration(it) }
    return Tile(
        names = names.shortest(short).map { TileName(it, duration) },
        value = target.value ?: stringResource(R.string.home_unknown),
        strong = source is TargetSource.Temporary,
        spoken = spokenTarget(target),
        action = if (opens == HomeDestination.RUNNING_SCENE) R.string.home_a11y_change_scene else R.string.home_a11y_change_target,
        onClick = { onOpen(opens) }
    )
}

@Composable
private fun loopTile(loop: LoopState, basal: Basal, onOpen: (HomeDestination) -> Unit): Tile {
    val name = stringResource(loop.mode.label)
    val shortName = stringResource(loop.mode.short)
    // The time of the last run never gives way. At last the icon alone tells the mode.
    val withRun = listOf(TileName(name), TileName(shortName), TileName(stringResource(R.string.home_loop)))
    val names = when (loop.lastRun) {
        is LastRun.Late -> ageText(loop.lastRun.minutesAgo).let { run -> withRun.map { it.copy(detail = run) } }
        LastRun.NotYet  -> stringResource(R.string.home_loop_not_run_yet).let { run -> withRun.map { it.copy(detail = run) } }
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
        state = if (loop.isUsual) null else if (loop.pumpReady || loop.mode.stopped) loop.mode.icon else Icons.Filled.Error,
        nameMark = when (loop.smb) {
            Smb.ALLOWED     -> HomeIcons.SmbAllowed
            Smb.NOT_ALLOWED -> HomeIcons.SmbNotAllowed
            null            -> null
        },
        alert = SupplyLevel.WARNING.takeIf { loop.needsAttention },
        card = HomeCard.LOOP,
        spoken = spokenLoop(loop, basal),
        action = R.string.home_a11y_change_loop_mode,
        onClick = { onOpen(HomeDestination.LOOP_MODE) }
    )
    if (loop.suggestion != null) return suggestionTile(tile, loop.suggestion) { onOpen(HomeDestination.LOOP_SUGGESTION) }
    return when {
        !loop.pumpReady     -> tile.copy(value = stringResource(R.string.home_off_short_pump_not_ready), units = emptyList(), words = true)
        basal is Basal.Rate -> tile.copy(value = units(basal.unitsPerHour), change = basal.change?.icon)
        basal == Basal.Zero -> tile.copy(value = "0")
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
private fun profileTile(profile: ProfileState, opens: HomeDestination, onOpen: (HomeDestination) -> Unit): Tile {
    val tile = Tile(
        names = listOf(TileName(stringResource(R.string.home_profile), (profile as? ProfileState.Active)?.minutesLeft?.let { shortDuration(it) })),
        value = stringResource(R.string.home_unknown),
        words = true,
        card = HomeCard.PROFILE,
        spoken = spokenProfile(profile),
        action = if (opens == HomeDestination.RUNNING_SCENE) R.string.home_a11y_change_scene else R.string.home_a11y_change_profile,
        onClick = { onOpen(opens) }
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
private fun suppliesTile(supplies: List<Supply>, onClick: () -> Unit): Tile {
    val due = supplies.filter { it.level != SupplyLevel.OK }
    val worst = due.firstOrNull()
    val reservoir = supplies.firstOrNull { it.kind == SupplyKind.RESERVOIR }
    val shown = worst ?: reservoir
    // How much is left tells more than the age, which is in the sheet.
    val age = shown?.age?.takeIf { shown.value == null && !shown.empty }
    val text = age ?: shown?.value ?: shown?.valueText() ?: stringResource(R.string.home_unknown)
    // "148 U" has one, "64%" has none.
    val unit = if (age != null) stringResource(R.string.home_unit_old) else text.substringAfterLast(' ', "")
    val spoken = if (due.isEmpty()) reservoir?.let { spokenSupply(it) } else due.map { spokenSupply(it) }.joinToString(", ")
    return Tile(
        names = listOf(TileName(stringResource((shown?.kind ?: SupplyKind.RESERVOIR).label), if (due.size > 1) stringResource(R.string.home_supplies_more, due.size - 1) else null)),
        value = text.removeSuffix(unit).trimEnd(),
        units = listOfNotNull(unit.ifEmpty { null }),
        words = unit.isEmpty(),
        state = worst?.level?.icon,
        alert = worst?.level,
        card = HomeCard.SUPPLIES,
        spoken = listOfNotNull(stringResource(R.string.home_supplies), spoken).joinToString(", "),
        action = R.string.home_a11y_see_supplies,
        onClick = onClick
    )
}

internal val LoopMode.icon: ImageVector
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

/** Of insulin, or of insulin per hour. */
internal fun units(amount: Double): String = "%.2f".format(Locale.getDefault(), amount)

/** Whole hours from 10 hours on, whole days from 2 days on: there is no room for more. */
@Composable
internal fun shortDuration(minutes: Int): String = when {
    minutes < 60                            -> stringResource(R.string.home_duration_minutes, minutes)
    minutes >= 48 * 60                      -> stringResource(R.string.home_duration_days, minutes / (24 * 60))
    minutes >= 10 * 60 || minutes % 60 == 0 -> stringResource(R.string.home_duration_hours, minutes / 60)
    else                                    -> stringResource(R.string.home_duration_hours_minutes, minutes / 60, minutes % 60)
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
            stringResource(R.string.home_a11y_temp_target, value, source.scene?.let { stringResource(R.string.home_a11y_by_scene, it) } ?: stringResource(source.reason)),
            source.minutesLeft?.let { spokenLeft(it) }
        ).joinToString(", ")
    }
}

@Composable
internal fun spokenLoop(loop: LoopState, basal: Basal): String = listOfNotNull(
    stringResource(loop.mode.spoken),
    loop.smb?.let { stringResource(it.spoken) },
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

@Composable
internal fun Supply.valueText(): String =
    if (empty) stringResource(R.string.home_empty) else listOfNotNull(value, age).joinToString(", ").ifEmpty { stringResource(R.string.home_unknown) }

@Composable
internal fun spokenSupply(supply: Supply): String {
    val label = stringResource(supply.kind.label)
    if (!supply.empty && supply.value == null && supply.age == null) return stringResource(R.string.home_a11y_supply_unknown, label)
    return listOfNotNull(stringResource(R.string.home_a11y_supply, label, supply.valueText()), supply.note?.let { stringResource(it) }).joinToString(", ")
}
