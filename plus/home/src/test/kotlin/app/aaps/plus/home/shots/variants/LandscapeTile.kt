package app.aaps.plus.home.shots.variants

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.HomeCard
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.SupplyLevel
import app.aaps.plus.home.asDp
import app.aaps.plus.home.color
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.fitting
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.labelSizes
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.lineDp
import app.aaps.plus.home.smaller
import app.aaps.plus.home.steady

/**
 * As upright, but [change] can carry the color of an alert, and a name and its time are measured as they are drawn: apart.
 * What every tile is made of. The upper line says what it is and, after a dot, how long it lasts or lasted. The lower line
 * is the value with its unit. An icon before the name is a state, a [mark] at the end of the lower line is something to do
 * or something that runs.
 */
@Immutable
internal data class Tile(
    /** From the wanted one to the one for the least room. */
    val names: List<TileName>,
    val value: String,
    /** What follows the value, from the wanted one to the one for the least room. */
    val units: List<String> = emptyList(),
    /** [value] is words, which may get smaller than a figure. Only the end of a name the user gave can be cut. */
    val words: Boolean = false,
    /** Which way the value was changed. */
    val change: ImageVector? = null,
    val state: ImageVector? = null,
    val alert: SupplyLevel? = null,
    /** The name has the ink of the value, as with an [alert]: something is not as usual. */
    val strong: Boolean = false,
    val mark: TileMark? = null,
    val asks: TileAsks = TileAsks.NOTHING,
    /** Which one it is, where it can say the same as an alert. */
    val card: HomeCard? = null,
    val spoken: String,
    /** The button in words, where [mark] stands for one. */
    val spokenButton: String? = null,
    /** What a tap does, for a screen reader. */
    @param:StringRes val action: Int,
    val onClick: () -> Unit
)

@Immutable
internal data class TileName(val name: String, val detail: String? = null) {

    val end: String get() = detail?.let { " · $it" }.orEmpty()
}

@Immutable
internal sealed interface TileMark {

    /** A tap adds to the value. */
    data object Add : TileMark

    /** What a tap does, where "+" would promise too much. */
    data class Words(val text: String) : TileMark

    /** [share] is what is given or left, null when that is not known. With [details] the mark is a button of its own. */
    data class Progress(val share: Float?, val icon: ImageVector, val details: TileButton? = null) : TileMark
}

@Immutable
internal class TileButton(val spoken: String, val onClick: () -> Unit)

/** Only a tile that waits for the user is filled. */
internal enum class TileAsks { NOTHING, REVIEW, ACTION }

/** The same for all tiles, whatever they say. */
@Composable
@ReadOnlyComposable
private fun tileHeight(): Dp = labelStyle.lineDp + valueHeight() + HomeGrid.tileInset * 2

@Composable
@ReadOnlyComposable
private fun valueHeight(): Dp = maxOf(figureStyle.lineDp, HomeGrid.mark)

@Composable
internal fun Tile(tile: Tile, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (color, ink, quiet) = when (tile.asks) {
        TileAsks.NOTHING -> Triple(scheme.surfaceContainer, scheme.onSurface, scheme.onSurfaceVariant)
        TileAsks.REVIEW  -> Triple(scheme.secondaryContainer, scheme.onSecondaryContainer, scheme.onSecondaryContainer)
        TileAsks.ACTION  -> Triple(homeColors.act, homeColors.onAct, homeColors.onAct)
    }
    val action = stringResource(tile.action)
    val shape = MaterialTheme.shapes.large
    Box(modifier.height(tileHeight()).semantics { isTraversalGroup = true }) {
        Surface(
            onClick = tile.onClick,
            shape = shape,
            color = color,
            contentColor = ink,
            modifier = Modifier.fillMaxSize().semantics {
                role = Role.Button
                onClick(action, null)
            }
        ) {
            BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = HomeGrid.tilePadding), contentAlignment = Alignment.CenterStart) {
                val room = maxWidth
                Column(Modifier.clearAndSetSemantics { contentDescription = tile.spoken }) {
                    NameLine(tile, room, quiet, ink)
                    ValueLine(tile, room, quiet)
                }
                // Android leaves out a node that another one covers: this must cover neither the texts nor lie under the details.
                if (tile.spokenButton != null) Box(Modifier.size(HomeGrid.mark).align(Alignment.BottomCenter).semantics { contentDescription = tile.spokenButton })
            }
        }
        (tile.mark as? TileMark.Progress)?.details?.let { details ->
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(HomeGrid.mark + HomeGrid.tilePadding * 2)
                    .clip(shape)
                    .clickable(role = Role.Button, onClick = details.onClick)
                    .semantics { contentDescription = details.spoken }
            )
        }
    }
}

/** A long line gets smaller, then takes a shorter name. At last the name is cut, never the time. */
@Composable
private fun NameLine(tile: Tile, room: Dp, quiet: Color, ink: Color) {
    val iconSize = 17.dp * HomeGrid.iconScale
    val sizes = labelSizes
    val icon = if (tile.state == null) 0.dp else iconSize + ICON_GAP
    val strong = tile.strong || tile.alert != null
    val base = if (!strong) labelStyle else labelStyle.copy(fontWeight = FontWeight.Medium)
    val color = if (strong) ink else quiet
    val looks = tile.names.flatMap { name -> sizes.map { name to base.smaller(it) } }
    val (name, style) = fitting(looks, room - icon) { (name, its) -> listOf(name.name to its, name.end to its) }
    Row(Modifier.height(labelStyle.lineDp), verticalAlignment = Alignment.CenterVertically) {
        if (tile.state != null) Icon(tile.state, contentDescription = null, tint = tile.alert?.color ?: color, modifier = Modifier.padding(end = ICON_GAP).size(iconSize))
        Text(name.name, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (name.detail != null) Text(name.end, style = style, color = color, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun ValueLine(tile: Tile, room: Dp, quiet: Color) {
    val label = labelStyle
    val sizes = labelSizes
    val figure = figureStyle
    val medium = MaterialTheme.typography.titleMedium.steady.copy(fontWeight = FontWeight.Normal)
    val large = listOf(figure, medium)
    val small = if (tile.words) sizes.map(label::smaller) else listOf(medium.smaller(0.86f), label.smaller(SMALLEST_FIGURE / label.fontSize.asDp()))
    val changeSize = label.fontSize.asDp() * 1.15f
    val button = (tile.mark as? TileMark.Words)?.text.orEmpty()
    val aside = (if (tile.change == null) 0.dp else changeSize + ICON_GAP) + when (tile.mark) {
        null               -> 0.dp
        is TileMark.Words  -> HomeGrid.gap
        else               -> HomeGrid.mark + 2.dp
    }
    val units = tile.units.map { " $it" }.ifEmpty { listOf("") }
    fun looks(styles: List<TextStyle>, sizes: List<Float>) = units.flatMap { unit -> styles.flatMap { style -> sizes.map { Triple(style, label.smaller(it), unit) } } }
    // What follows a large value takes its short form before anything gets small.
    val looks = looks(if (tile.words) large + small else large, GOOD_SIZES) + looks(large + small, sizes)
    val (style, unitStyle, unit) = fitting(looks, room - aside, otherwise = if (tile.words) Triple(medium, label, units.first()) else looks.last()) { (its, itsUnit, unit) -> listOf(tile.value to its, unit + button to itsUnit) }
    // Smaller text is lowered to the line the figures of the other tiles stand on.
    val lowered = (figure.fontSize.asDp() - style.fontSize.asDp()) * 0.36f
    Row(Modifier.fillMaxWidth().height(valueHeight()), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(tile.value, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).alignByBaseline().offset(y = lowered))
            if (unit.isNotEmpty()) Text(unit, style = unitStyle, color = quiet, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline().offset(y = lowered))
            if (tile.change != null) Icon(tile.change, contentDescription = null, tint = tile.alert?.color ?: LocalContentColor.current, modifier = Modifier.padding(start = ICON_GAP).size(changeSize))
        }
        when (tile.mark) {
            null                 -> Unit
            is TileMark.Words    -> Text(button, style = unitStyle.copy(fontWeight = FontWeight.Medium), color = MaterialTheme.colorScheme.primary, maxLines = 1, softWrap = false, modifier = Modifier.offset(y = 2.dp))
            TileMark.Add         -> AddMark(urgent = tile.asks == TileAsks.ACTION)
            is TileMark.Progress -> ProgressMark(tile.mark, quiet)
        }
    }
}

@Composable
private fun AddMark(urgent: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.size(HomeGrid.mark).background(if (urgent) homeColors.onAct else scheme.surfaceBright, CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Add, contentDescription = null, tint = if (urgent) homeColors.act else scheme.primary, modifier = Modifier.size(20.dp * HomeGrid.iconScale))
    }
}

@Composable
private fun ProgressMark(mark: TileMark.Progress, tint: Color) {
    Box(Modifier.size(HomeGrid.mark), contentAlignment = Alignment.Center) {
        if (mark.share != null) CircularProgressIndicator(
            progress = { mark.share },
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.outlineVariant,
            strokeWidth = 2.5.dp,
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
            modifier = Modifier.fillMaxSize()
        )
        Icon(mark.icon, contentDescription = null, tint = tint, modifier = Modifier.size(15.dp * HomeGrid.iconScale))
    }
}

/** Shares of the text size that are read as well as the full one. */
private val GOOD_SIZES = listOf(1f, 0.93f, 0.86f)
private val SMALLEST_FIGURE = 14.dp
private val ICON_GAP = 4.dp
