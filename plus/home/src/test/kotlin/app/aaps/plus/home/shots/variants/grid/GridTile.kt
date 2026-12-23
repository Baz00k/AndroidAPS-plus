package app.aaps.plus.home.shots.variants.grid

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * What every tile is made of. The upper line says what it is and, after a dot, [detail]: how long it lasts or lasted.
 * The lower line is the figure with its [unit]. The [mark] stands at the end of that line.
 */
@Immutable
internal data class Tile(
    val name: String,
    val value: String,
    val mark: TileMark,
    val detail: String? = null,
    val unit: String? = null,
    /** Which way the value was changed. */
    val change: ImageVector? = null,
    val asks: TileAsks = TileAsks.NOTHING,
    val onClick: () -> Unit
)

@Immutable
internal sealed interface TileMark {

    /** What the tile is about, or the state it is in. */
    data class Shape(val icon: ImageVector, val alert: TileAlert? = null) : TileMark

    /** A tap adds to the value. */
    data object Add : TileMark

    /** Something runs: [share] of it is left or done. With [onClick] the mark is a button of its own. */
    data class Running(val share: Float, val icon: ImageVector, val spoken: String? = null, val onClick: (() -> Unit)? = null) : TileMark
}

internal enum class TileAlert { WARNING, CRITICAL }

/** Only a tile that waits for the user is filled. */
internal enum class TileAsks { NOTHING, REVIEW, ACTION }

/** The same for all tiles, whatever they say. */
@Composable
@ReadOnlyComposable
internal fun tileHeight(): Dp = labelStyle.lineDp + valueStyles.first().lineDp + GridSize.tileInset * 2

@Composable
internal fun GridTile(tile: Tile, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (color, ink, quiet) = when (tile.asks) {
        TileAsks.NOTHING -> Triple(scheme.surfaceContainer, scheme.onSurface, scheme.onSurfaceVariant)
        TileAsks.REVIEW  -> Triple(scheme.secondaryContainer, scheme.onSecondaryContainer, scheme.onSecondaryContainer)
        TileAsks.ACTION  -> Triple(scheme.error, scheme.onError, scheme.onError)
    }
    Surface(
        onClick = tile.onClick,
        shape = MaterialTheme.shapes.large,
        color = color,
        contentColor = ink,
        modifier = modifier.height(tileHeight()).semantics { role = Role.Button }
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = maxWidth
            Column(Modifier.padding(horizontal = GridSize.tilePadding, vertical = GridSize.tileInset)) {
                NameLine(tile, width - GridSize.tilePadding * 2, quiet)
                ValueLine(tile, width - GridSize.tilePadding - GridSize.markInset - GridSize.mark - 4.dp, quiet)
            }
            Mark(tile, quiet, Modifier.align(Alignment.BottomEnd).padding(end = GridSize.markInset, bottom = tileHeight() / 2 - GridSize.mark / 2 - labelStyle.lineDp / 2))
        }
    }
}

/** A long line gets smaller first. Then the name gives way, never the time. */
@Composable
private fun NameLine(tile: Tile, room: Dp, color: Color) {
    val detail = tile.detail?.let { " · $it" }.orEmpty()
    val alert = (tile.mark as? TileMark.Shape)?.alert != null
    val base = if (alert) labelStyle.copy(fontWeight = FontWeight.Medium) else labelStyle
    val nameColor = if (alert) MaterialTheme.colorScheme.onSurface else color
    val style = fitting(listOf(1f, 0.93f, 0.86f, 0.8f).map { base.smaller(it) }, room) { listOf(tile.name + detail to it) }
    Row(Modifier.height(labelStyle.lineDp), verticalAlignment = Alignment.CenterVertically) {
        Text(tile.name, style = style, color = nameColor, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (detail.isNotEmpty()) Text(detail, style = style, color = nameColor, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun ValueLine(tile: Tile, room: Dp, quiet: Color) {
    val unit = tile.unit?.let { " $it" }.orEmpty()
    val changeRoom = if (tile.change == null) 0.dp else CHANGE_SIZE + 4.dp
    val figure = valueStyles.first()
    val (style, unitStyle) = fitting(valueStyles.flatMap { listOf(it to labelStyle, it to labelStyle.smaller(0.86f)) }, room - changeRoom) { listOf(tile.value to it.first, unit to it.second) }
    // Smaller text is lowered to the line the figures of the other tiles stand on.
    val lowered = (figure.fontSize.asDp() - style.fontSize.asDp()) * 0.36f
    Row(Modifier.fillMaxWidth().height(valueStyles.first().lineDp).padding(end = GridSize.mark), verticalAlignment = Alignment.CenterVertically) {
        Text(tile.value, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).alignByBaseline().offset(y = lowered))
        if (unit.isNotEmpty()) Text(unit, style = unitStyle, color = quiet, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline().offset(y = lowered))
        if (tile.change != null) Icon(tile.change, contentDescription = null, modifier = Modifier.padding(start = 4.dp).size(CHANGE_SIZE))
    }
}

@Composable
private fun Mark(tile: Tile, quiet: Color, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val urgent = tile.asks == TileAsks.ACTION
    Box(modifier.size(GridSize.mark), contentAlignment = Alignment.Center) {
        when (val mark = tile.mark) {
            is TileMark.Shape   -> Icon(
                imageVector = mark.icon,
                contentDescription = null,
                tint = when (mark.alert) {
                    TileAlert.WARNING  -> clinicalColors.warning
                    TileAlert.CRITICAL -> clinicalColors.critical
                    null               -> quiet
                },
                modifier = Modifier.size(GridSize.icon)
            )

            TileMark.Add        -> Box(Modifier.fillMaxSize().background(if (urgent) scheme.onError else scheme.surfaceBright, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Add, contentDescription = null, tint = if (urgent) scheme.error else scheme.primary, modifier = Modifier.size(20.dp * GridSize.iconScale))
            }

            is TileMark.Running -> {
                CircularProgressIndicator(
                    progress = { mark.share },
                    color = scheme.primary,
                    trackColor = scheme.outlineVariant,
                    strokeWidth = 3.dp,
                    strokeCap = StrokeCap.Round,
                    gapSize = 0.dp,
                    modifier = Modifier.size(GridSize.mark)
                )
                Icon(mark.icon, contentDescription = null, tint = if (mark.onClick == null) quiet else scheme.onSurface, modifier = Modifier.size(14.dp * GridSize.iconScale))
                if (mark.onClick != null) Box(
                    Modifier
                        .requiredSize(48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = mark.onClick)
                        .semantics { mark.spoken?.let { contentDescription = it } }
                )
            }
        }
    }
}

/** The first of [styles] in which the parts fit [room] side by side, or the last one. */
@Composable
private fun <T> fitting(styles: List<T>, room: Dp, parts: (T) -> List<Pair<String, TextStyle>>): T {
    val measurer = rememberTextMeasurer()
    val roomPx = with(LocalDensity.current) { room.roundToPx() }
    return styles.firstOrNull { style -> parts(style).sumOf { (text, its) -> measurer.measure(text, its, softWrap = false, maxLines = 1).size.width } <= roomPx } ?: styles.last()
}

private fun TextStyle.smaller(share: Float) = if (share == 1f) this else copy(fontSize = fontSize * share, letterSpacing = 0.sp)

internal val labelStyle: TextStyle
    @Composable @ReadOnlyComposable
    get() = MaterialTheme.typography.bodyMedium.steady

/** For figures. Only words that are too long for the first get the second or third. */
internal val valueStyles: List<TextStyle>
    @Composable @ReadOnlyComposable
    get() = with(MaterialTheme.typography) { listOf(titleLarge.steady, titleMedium.steady.copy(fontWeight = FontWeight.Normal), titleSmall.steady.copy(fontWeight = FontWeight.Normal)) }

private val CHANGE_SIZE = 18.dp
