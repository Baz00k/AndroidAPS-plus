package app.aaps.plus.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em

/** From this text size on, home gives a value its own line and drops what repeats it. */
private const val BIG_TEXT_SCALE = 1.6f

/** Above this text size a label and its value, or the target and the loop, no longer share a line. */
internal const val ONE_LINE_SCALE = 1.1f

internal val isBigText: Boolean
    @Composable @ReadOnlyComposable
    get() = LocalDensity.current.fontScale >= BIG_TEXT_SCALE

/**
 * [size] in sp for text that is large already. It takes only [share] of the text size the user set, so that at 200 %
 * all values still fit on the first screen.
 */
@Composable
@ReadOnlyComposable
internal fun largeText(size: Int, share: Float): TextUnit = with(LocalDensity.current) { (size * (1 + (fontScale - 1) * share)).dp.toSp() }

/** Digits of equal width, so that a value does not move when it changes. */
internal fun homeText(size: TextUnit, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontSize = size,
    fontWeight = weight,
    lineHeight = 1.15.em,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    fontFeatureSettings = "tnum"
)
