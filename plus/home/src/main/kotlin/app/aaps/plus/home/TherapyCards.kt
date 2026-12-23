package app.aaps.plus.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/** The target, loop, profile and supplies cards. [width] is what they share. */
@Composable
internal fun TherapyCards(therapy: Therapy, width: Dp, narrow: Boolean, onOpen: (HomeDestination) -> Unit, modifier: Modifier = Modifier) {
    val fontScale = LocalDensity.current.fontScale
    val loopAlone = fontScale > ONE_LINE_SCALE
    val firstShare = if (narrow) 0.36f else 0.4f
    val targetWidth = if (loopAlone) width else (width - GAP) * firstShare
    val loopWidth = if (loopAlone) width else (width - GAP) * (1 - firstShare)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(GAP)) {
        CardPair(
            stacked = loopAlone,
            firstShare = firstShare,
            first = { TargetCard(therapy.target, targetWidth, wide = loopAlone, onClick = { onOpen(HomeDestination.TEMP_TARGETS) }, modifier = it) },
            second = {
                LoopCard(
                    loop = therapy.loop,
                    basal = therapy.basal,
                    width = loopWidth,
                    onClick = { onOpen(if (therapy.loop.suggestion != null) HomeDestination.LOOP_SUGGESTION else HomeDestination.LOOP_MODE) },
                    modifier = it
                )
            }
        )
        CardPair(
            stacked = isBigText,
            firstShare = if (loopAlone) 0.45f else firstShare,
            first = { ProfileCard(therapy.profile, showIcon = !narrow || isBigText, onClick = { onOpen(HomeDestination.PROFILES) }, modifier = it) },
            second = { SuppliesCard(therapy.supplies, onClick = { onOpen(HomeDestination.SUPPLIES) }, modifier = it) }
        )
    }
}

@Composable
private fun CardPair(stacked: Boolean, firstShare: Float, first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    if (stacked) {
        first(Modifier.fillMaxWidth())
        second(Modifier.fillMaxWidth())
    } else Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(GAP)) {
        first(Modifier.weight(firstShare).fillMaxHeight())
        second(Modifier.weight(1 - firstShare).fillMaxHeight())
    }
}

@Composable
private fun StateCard(
    spoken: String,
    onClick: () -> Unit,
    minHeight: Dp,
    modifier: Modifier,
    slim: Boolean = false,
    color: Color = homeColors.card,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    border: BorderStroke? = BorderStroke(1.dp, homeColors.cardEdge),
    content: @Composable BoxScope.() -> Unit
) = Surface(
    onClick = onClick,
    shape = RoundedCornerShape(if (slim) 12.dp else 16.dp),
    color = color,
    contentColor = contentColor,
    border = border,
    modifier = modifier.semantics { role = Role.Button }
) {
    Box(
        modifier = Modifier
            .heightIn(min = minHeight)
            .padding(horizontal = CARD_PADDING)
            .clearAndSetSemantics { contentDescription = spoken },
        contentAlignment = Alignment.CenterStart
    ) { content() }
}

@Composable
private fun TargetCard(target: Target, width: Dp, wide: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val timeLeft = (target.source as? TargetSource.Temporary)?.timeLeft
    StateCard(spokenTarget(target), onClick, minHeight = if (wide) 48.dp else 70.dp, modifier = modifier) {
        TargetText(target, width - CARD_PADDING * 2, wide, Modifier.padding(top = 4.dp, bottom = if (timeLeft != null) 11.dp else 4.dp))
        if (timeLeft != null) Box(
            Modifier
                .align(Alignment.BottomStart)
                .padding(bottom = 6.dp)
                .fillMaxWidth()
                .height(3.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.24f))
        ) {
            Box(Modifier.fillMaxWidth(timeLeft.share).fillMaxHeight().background(MaterialTheme.colorScheme.primary, CircleShape))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TargetText(target: Target, width: Dp, wide: Boolean, modifier: Modifier = Modifier) {
    val source = target.source
    val minutes = (source as? TargetSource.Temporary)?.timeLeft?.minutes
    val label = when (source) {
        TargetSource.Profile      -> stringResource(R.string.home_target)
        TargetSource.Loop         -> stringResource(R.string.home_target_by_loop)
        is TargetSource.Temporary -> stringResource(
            if (source.scene != null) R.string.home_target_by_scene else R.string.home_target_temporary,
            stringResource(source.reason)
        )
    }
    val value = target.value ?: stringResource(R.string.home_unknown)
    val labelText = @Composable { Text(label, style = homeText(14.sp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
    val valueText = @Composable { Text(value, style = homeText(22.sp, FontWeight.Medium), maxLines = 1) }
    if (wide) FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        labelText()
        valueText()
        minutes?.let { TimeLeftText(it) }
    } else Column(modifier) {
        // Not a FlowRow: it does not tell the row that makes both cards equally high about its second line.
        val measurer = rememberTextMeasurer()
        val oneLine = minutes == null || with(LocalDensity.current) {
            val texts = measurer.measure(value, homeText(22.sp, FontWeight.Medium)).size.width + measurer.measure(shortDuration(minutes), homeText(14.sp)).size.width
            texts + (8.dp + 4.dp).toPx() + 14.sp.toPx() <= width.toPx()
        }
        labelText()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            valueText()
            if (oneLine && minutes != null) TimeLeftText(minutes)
        }
        if (!oneLine) TimeLeftText(minutes, 12.sp)
    }
}

@Composable
private fun TimeLeftText(minutes: Int, size: TextUnit = 14.sp) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    Icon(Icons.Outlined.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(iconSize(size)))
    Text(shortDuration(minutes), style = homeText(size), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
}

@Composable
private fun LoopCard(loop: LoopState, basal: Basal, width: Dp, onClick: () -> Unit, modifier: Modifier) = StateCard(
    spoken = spokenLoop(loop, basal),
    onClick = onClick,
    minHeight = when {
        isBigText                                       -> 90.dp
        LocalDensity.current.fontScale > ONE_LINE_SCALE -> 62.dp
        else                                            -> 70.dp
    },
    border = if (loop.suggestion != null) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, homeColors.cardEdge),
    modifier = modifier
) { LoopText(loop, basal, width - CARD_PADDING * 2) }

/** Two lines in every mode: the text gets smaller, down to 12 sp, before a line would break. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LoopText(loop: LoopState, basal: Basal, width: Dp) {
    val suggestion = loop.suggestion
    val icon = if (isBigText) 32.dp else 28.dp
    val iconGap = if (isBigText) 6.dp else 10.dp
    val mode = stringResource(loop.mode.label)
    val fullDetail = when {
        suggestion != null             -> stringResource(R.string.home_review)
        loop.lastRun is LastRun.Late   -> ageText(loop.lastRun.minutesAgo)
        loop.lastRun == LastRun.NotYet -> stringResource(R.string.home_loop_not_run_yet)
        else                           -> loop.minutesLeft?.let { shortDuration(it) }
    }
    val basalLabel = stringResource(R.string.home_basal)
    val second = when {
        suggestion != null    -> suggestionText(suggestion, basal)
        !loop.pumpReady       -> stringResource(R.string.home_off_short_pump_not_ready)
        basal is Basal.Rate   -> stringResource(R.string.home_basal_rate, rateText(basal.unitsPerHour))
        basal == Basal.Zero   -> stringResource(R.string.home_basal_zero)
        else                  -> stringResource(R.string.home_unknown)
    }
    val showsBasal = suggestion == null && loop.pumpReady
    val basalIcon = when {
        suggestion != null                                      -> null
        basal == Basal.Zero                                     -> Icons.Filled.VerticalAlignBottom
        (basal as? Basal.Rate)?.change == BasalChange.INCREASED -> Icons.Filled.ArrowUpward
        (basal as? Basal.Rate)?.change == BasalChange.REDUCED   -> Icons.Filled.ArrowDownward
        else                                                    -> null
    }

    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    fun size(sp: Int, scale: Float) = (sp * scale).coerceAtLeast(SMALLEST_TEXT).sp
    fun secondSize(scale: Float) = size(if (basal == Basal.Zero && suggestion == null) 16 else 14, scale)
    fun secondWeight() = if (basal == Basal.Zero && suggestion == null) FontWeight.Bold else FontWeight.Medium
    fun fits(scale: Float, detail: String?): Boolean = with(density) {
        fun width(text: String, size: TextUnit, weight: FontWeight = FontWeight.Normal) = measurer.measure(text, homeText(size, weight), softWrap = false, maxLines = 1).size.width
        val room = (width - icon - iconGap).toPx()
        val firstLine = width(mode, size(16, scale), FontWeight.Medium) + (detail?.let { TEXT_GAP.toPx() + width(it, size(14, scale)) } ?: 0f)
        val secondLine = width(second, secondSize(scale), secondWeight()) +
            (if (showsBasal) TEXT_GAP.toPx() + width(basalLabel, size(14, scale)) else 0f) +
            (if (basalIcon != null) TEXT_GAP.toPx() + size(16, scale).toPx() else 0f)
        maxOf(firstLine, secondLine) <= room
    }

    // Where even the smallest text is too long, the minutes beside the hours go.
    val hours = loop.minutesLeft?.takeIf { it >= 60 && loop.lastRun == null && suggestion == null }?.let { stringResource(R.string.home_duration_hours, it / 60) }
    val detail = if (hours == null || fits(TEXT_SCALES.last(), fullDetail)) fullDetail else hours
    val scale = TEXT_SCALES.firstOrNull { fits(it, detail) } ?: TEXT_SCALES.last()

    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(iconGap)) {
        Icon(
            imageVector = if (loop.pumpReady || loop.mode.stopped) loop.mode.icon else Icons.Filled.Error,
            contentDescription = null,
            tint = if (loop.needsAttention) homeColors.warning else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(icon)
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = if (suggestion != null) Arrangement.SpaceBetween else Arrangement.spacedBy(TEXT_GAP)
            ) {
                Text(mode, style = homeText(size(16, scale), FontWeight.Medium), modifier = Modifier.alignByBaseline())
                if (detail != null) Text(
                    text = detail,
                    style = homeText(size(14, scale), if (suggestion != null) FontWeight.Medium else FontWeight.Normal),
                    color = if (suggestion != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.alignByBaseline()
                )
            }
            if (suggestion != null) Text(second, style = homeText(size(14, scale), FontWeight.Medium), color = MaterialTheme.colorScheme.primary)
            else FlowRow(horizontalArrangement = Arrangement.spacedBy(TEXT_GAP), itemVerticalAlignment = Alignment.CenterVertically) {
                if (showsBasal) Text(basalLabel, style = homeText(size(14, scale)), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(second, style = homeText(secondSize(scale), secondWeight()))
                if (basalIcon != null) Icon(basalIcon, contentDescription = null, modifier = Modifier.size(iconSize(size(16, scale))))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileCard(profile: ProfileState, showIcon: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val spoken = spokenProfile(profile)
    if (profile == ProfileState.None) return StateCard(
        spoken, onClick, slimHeight(), modifier, slim = true, color = homeColors.act, contentColor = homeColors.onAct, border = null
    ) {
        Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (showIcon) Icon(Icons.Filled.Report, contentDescription = null, modifier = Modifier.size(iconSize(20.sp)))
            Column {
                Text(stringResource(R.string.home_no_profile), style = homeText(14.sp, FontWeight.Medium))
                Text(stringResource(R.string.home_choose), style = homeText(14.sp))
            }
        }
    }
    StateCard(spoken, onClick, slimHeight(), modifier, slim = true) {
        val active = profile as? ProfileState.Active
        if (active?.changed == true) FlowRow(
            modifier = Modifier.padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            // A long name gives way, the change never does.
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(active.name, style = homeText(14.sp, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Text(changeText(active), style = homeText(14.sp, FontWeight.Medium), maxLines = 1, softWrap = false)
            }
            active.minutesLeft?.let { TimeLeftText(it) }
        } else LabelledText(stringResource(R.string.home_profile), active?.name ?: stringResource(R.string.home_unknown))
    }
}

@Composable
private fun LabelledText(label: String, value: String) = Text(
    text = buildAnnotatedString {
        withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) { append(label) }
        append(' ')
        withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(value) }
    },
    style = homeText(14.sp),
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
    modifier = Modifier.padding(vertical = 4.dp)
)

/** Shows the reservoir while all is well, otherwise the worst item and how many more there are. */
@Composable
private fun SuppliesCard(supplies: List<Supply>, onClick: () -> Unit, modifier: Modifier) {
    val due = supplies.filter { it.level != SupplyLevel.OK }
    val worst = due.firstOrNull()
    val reservoir = supplies.firstOrNull { it.kind == SupplyKind.RESERVOIR }
    val spoken = if (due.isEmpty()) reservoir?.let { spokenSupply(it) } else due.map { spokenSupply(it) }.joinToString(", ")
    StateCard(listOfNotNull(stringResource(R.string.home_supplies), spoken).joinToString(", "), onClick, slimHeight(), modifier, slim = true) {
        if (worst == null) LabelledText(stringResource(R.string.home_reservoir), reservoir?.valueText() ?: stringResource(R.string.home_unknown))
        else Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SupplyLevelIcon(worst.level, Modifier.size(iconSize(20.sp)))
            Text("${stringResource(worst.kind.label)} ${worst.valueText()}", style = homeText(14.sp, FontWeight.Medium), modifier = Modifier.weight(1f))
            if (due.size > 1) Text("+${due.size - 1}", style = homeText(14.sp, FontWeight.Medium))
        }
    }
}

@Composable
internal fun SupplyLevelIcon(level: SupplyLevel, modifier: Modifier = Modifier) = Icon(
    imageVector = if (level == SupplyLevel.CRITICAL) Icons.Filled.Report else Icons.Outlined.WarningAmber,
    contentDescription = null,
    tint = if (level == SupplyLevel.CRITICAL) homeColors.critical else homeColors.warning,
    modifier = modifier
)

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

/** An icon as large as the text beside it. */
@Composable
private fun iconSize(size: TextUnit): Dp = with(LocalDensity.current) { size.toDp() }

private fun rateText(unitsPerHour: Double) = "%.2f".format(Locale.getDefault(), unitsPerHour)

/** Whole hours from 10 hours on, whole days from 2 days on: the card has no room for more. */
@Composable
private fun shortDuration(minutes: Int): String = when {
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
        val to = rateText(suggestion.unitsPerHour)
        val duration = shortDuration(suggestion.minutes)
        if (from == null) stringResource(R.string.home_suggested_rate, to, duration) else stringResource(R.string.home_suggested_change, rateText(from), to, duration)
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
        is Basal.Rate -> stringResource(R.string.home_a11y_basal, rateText(basal.unitsPerHour))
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
internal fun Supply.valueText(): String = if (empty) stringResource(R.string.home_empty) else value ?: stringResource(R.string.home_unknown)

@Composable
internal fun spokenSupply(supply: Supply): String {
    val label = stringResource(supply.kind.label)
    val value = (if (supply.empty) supply.valueText() else supply.value) ?: return stringResource(R.string.home_a11y_supply_unknown, label)
    return listOfNotNull(stringResource(R.string.home_a11y_supply, label, value), supply.note?.let { stringResource(it) }).joinToString(", ")
}

/** Leaves room for the second line of a FlowRow, which a row of equally high cards would not count. */
@Composable
private fun slimHeight(): Dp = if (isBigText) 48.dp else maxOf(48.dp, iconSize(14.sp) * 2.3f + 8.dp)

private const val SMALLEST_TEXT = 12f
private val TEXT_SCALES = listOf(1f, 0.95f, 0.9f, 0.85f, 0.8f, 0.75f)
private val GAP = 8.dp
private val CARD_PADDING = 12.dp
private val TEXT_GAP = 5.dp
