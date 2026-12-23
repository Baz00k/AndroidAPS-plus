package app.aaps.plus.home.shots.variants.open

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.Basal
import app.aaps.plus.home.BasalChange
import app.aaps.plus.home.HomeDestination
import app.aaps.plus.home.HomeIcons
import app.aaps.plus.home.LastRun
import app.aaps.plus.home.LoopMode
import app.aaps.plus.home.LoopState
import app.aaps.plus.home.ProfileState
import app.aaps.plus.home.R
import app.aaps.plus.home.Suggestion
import app.aaps.plus.home.Target
import app.aaps.plus.home.TargetSource
import app.aaps.plus.home.Therapy
import app.aaps.plus.home.ageText
import app.aaps.plus.home.isBigText
import java.util.Locale

/** [CHANGED] is on for a time or waits for an answer, [STOPPED] is a loop that may not work, [ACT] must be done now. */
internal enum class ChipTone { USUAL, CHANGED, STOPPED, ACT }

/** The one control of the page: icon, name and, quieter at the end, a detail. */
@Composable
internal fun Chip(
    icon: ImageVector?,
    text: String?,
    modifier: Modifier = Modifier,
    detail: String? = null,
    tone: ChipTone = ChipTone.USUAL,
    spoken: String? = null,
    textStyle: TextStyle = Type.strong,
    maxLines: Int = if (isBigText) 2 else 1,
    onClick: () -> Unit
) = ChipSurface(tone, spoken, onClick, modifier) {
    if (icon != null) ChipIcon(icon)
    if (text != null) Text(text, style = textStyle, maxLines = maxLines, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
    if (detail != null) Text(detail, style = textStyle.copy(fontWeight = FontWeight.Normal), color = tone.quiet, maxLines = 1, softWrap = false)
}

@Composable
private fun ChipIcon(icon: ImageVector) = Icon(icon, contentDescription = null, modifier = Modifier.size(growing(18.dp)))

@Composable
private fun ChipSurface(tone: ChipTone, spoken: String?, onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        // Half the height of one line, so that a chip of two lines does not become a blob.
        shape = RoundedCornerShape(Grid.chip / 2),
        color = when (tone) {
            ChipTone.USUAL   -> scheme.surfaceContainerHigh
            // Quieter than primaryContainer, which is a strong blue in the dark.
            ChipTone.CHANGED -> scheme.primary.copy(alpha = 0.2f).compositeOver(scheme.surface)
            ChipTone.STOPPED -> clinical.warningContainer
            ChipTone.ACT     -> scheme.error
        },
        contentColor = when (tone) {
            ChipTone.USUAL,
            ChipTone.CHANGED -> scheme.onSurface
            ChipTone.STOPPED -> clinical.onWarningContainer
            ChipTone.ACT     -> scheme.onError
        },
        modifier = modifier.semantics { role = Role.Button }
    ) {
        Row(
            modifier = Modifier.heightIn(min = Grid.chip).padding(horizontal = 12.dp, vertical = 4.dp)
                .then(if (spoken == null) Modifier else Modifier.clearAndSetSemantics { contentDescription = spoken }),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
    }
}

private val ChipTone.quiet: Color
    @Composable get() = when (this) {
        ChipTone.USUAL,
        ChipTone.CHANGED -> MaterialTheme.colorScheme.onSurfaceVariant
        ChipTone.STOPPED -> clinical.onWarningContainer
        ChipTone.ACT     -> MaterialTheme.colorScheme.onError
    }

/**
 * The loop with its basal over the whole width, target and profile below it. No state changes a place.
 * At the usual text size their touch targets of 48 dp meet, which leaves [Grid.gap] between what is seen.
 */
@Composable
internal fun TherapyChips(therapy: Therapy, onOpen: (HomeDestination) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(if (isBigText) Grid.gap else 0.dp)) {
    LoopChip(therapy.loop, therapy.basal) { onOpen(if (therapy.loop.suggestion != null) HomeDestination.LOOP_SUGGESTION else HomeDestination.LOOP_MODE) }
    val target = @Composable { modifier: Modifier -> TargetChip(therapy.target, modifier) { onOpen(HomeDestination.TEMP_TARGETS) } }
    val profile = @Composable { modifier: Modifier -> ProfileChip(therapy.profile, modifier) { onOpen(HomeDestination.PROFILES) } }
    if (isBigText) {
        target(Modifier.fillMaxWidth())
        profile(Modifier.fillMaxWidth())
    } else Row(horizontalArrangement = Arrangement.spacedBy(Grid.gap)) {
        target(Modifier.weight(1f))
        profile(Modifier.weight(1f))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LoopChip(loop: LoopState, basal: Basal, onClick: () -> Unit) {
    val suggestion = loop.suggestion
    val tone = when {
        loop.needsAttention -> ChipTone.STOPPED
        suggestion != null  -> ChipTone.CHANGED
        else                -> ChipTone.USUAL
    }
    ChipSurface(tone, spoken = null, onClick, Modifier.fillMaxWidth()) {
        ChipIcon(if (loop.pumpReady || loop.mode.stopped) loop.mode.icon else Icons.Filled.Error)
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.padding(end = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(loop.mode.label), style = Type.strong)
                val detail = when (val run = loop.lastRun) {
                    is LastRun.Late -> ageText(run.minutesAgo)
                    LastRun.NotYet  -> stringResource(R.string.home_loop_not_run_yet)
                    null            -> loop.minutesLeft?.let { duration(it) }
                }
                if (detail != null) Text(detail, style = Type.text, color = tone.quiet)
            }
            when {
                suggestion != null -> Text(suggestionText(suggestion, basal), style = Type.strong)
                !loop.pumpReady    -> Text(stringResource(R.string.home_off_short_pump_not_ready), style = Type.strong)
                else               -> BasalText(basal, tone)
            }
        }
        if (suggestion != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun BasalText(basal: Basal, tone: ChipTone) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(stringResource(R.string.home_basal), style = Type.text, color = tone.quiet)
    Text(
        text = when (basal) {
            Basal.Unknown -> stringResource(R.string.home_unknown)
            Basal.Zero    -> stringResource(R.string.home_basal_zero)
            is Basal.Rate -> stringResource(R.string.home_basal_rate, rate(basal.unitsPerHour))
        },
        style = Type.strong
    )
    val sign = when {
        basal == Basal.Zero                                     -> Icons.Filled.VerticalAlignBottom
        (basal as? Basal.Rate)?.change == BasalChange.INCREASED -> Icons.Filled.ArrowUpward
        (basal as? Basal.Rate)?.change == BasalChange.REDUCED   -> Icons.Filled.ArrowDownward
        else                                                    -> null
    }
    if (sign != null) Icon(sign, contentDescription = null, modifier = Modifier.size(growing(16.dp)))
}

@Composable
private fun TargetChip(target: Target, modifier: Modifier, onClick: () -> Unit) {
    val temporary = target.source as? TargetSource.Temporary
    val value = target.value ?: stringResource(R.string.home_unknown)
    Chip(
        icon = HomeIcons.Target,
        text = value,
        modifier = modifier,
        detail = temporary?.timeLeft?.let { duration(it.minutes) },
        tone = if (temporary != null) ChipTone.CHANGED else ChipTone.USUAL,
        onClick = onClick
    )
}

@Composable
private fun ProfileChip(profile: ProfileState, modifier: Modifier, onClick: () -> Unit) {
    val active = profile as? ProfileState.Active
    Chip(
        icon = if (profile == ProfileState.None) Icons.Filled.Report else HomeIcons.Profile,
        text = when (profile) {
            ProfileState.Unknown   -> stringResource(R.string.home_unknown)
            ProfileState.None      -> stringResource(R.string.home_choose_profile)
            is ProfileState.Active -> profile.name
        },
        modifier = modifier,
        detail = active?.takeIf { it.changed }?.let { changeText(it) },
        tone = when {
            profile == ProfileState.None -> ChipTone.ACT
            active?.changed == true      -> ChipTone.CHANGED
            else                         -> ChipTone.USUAL
        },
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

private fun rate(unitsPerHour: Double) = "%.2f".format(Locale.getDefault(), unitsPerHour)

/** Whole hours from 10 hours on, whole days from 2 days on. */
@Composable
internal fun duration(minutes: Int): String = when {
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
        val to = rate(suggestion.unitsPerHour)
        val time = duration(suggestion.minutes)
        if (from == null) stringResource(R.string.home_suggested_rate, to, time) else stringResource(R.string.home_suggested_change, rate(from), to, time)
    }
}

/** What a profile switch changed, or how long it still runs when it changed nothing else. */
@Composable
private fun changeText(profile: ProfileState.Active): String? = listOfNotNull(
    if (profile.percent != 100) stringResource(R.string.home_percent, profile.percent) else null,
    if (profile.shiftHours != 0) stringResource(R.string.home_hours_shift, profile.shiftHours) else null
).ifEmpty { listOfNotNull(profile.minutesLeft?.let { duration(it) }) }.joinToString(", ").ifEmpty { null }
