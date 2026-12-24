package app.aaps.plus.home.shots.variants.calm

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
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.shots.variants.grid.GridSize
import app.aaps.plus.home.shots.variants.grid.TileAlert
import app.aaps.plus.home.shots.variants.grid.TileAsks
import app.aaps.plus.home.shots.variants.grid.asDp
import app.aaps.plus.home.shots.variants.grid.clinicalColors
import app.aaps.plus.home.shots.variants.grid.labelStyle
import app.aaps.plus.home.shots.variants.grid.lineDp
import app.aaps.plus.home.shots.variants.grid.steady

/**
 * What every tile is made of, whatever its rank. The upper line says what it is and, after a dot, [detail]: how long it
 * lasts or lasted. The lower line is the figure with its [unit]. An icon before the name is a state, a [mark] at the end of
 * the lower line is something to do or something that runs; a tile with neither has no icon.
 */
@Immutable
internal data class CalmTile(
    val name: String,
    val value: String,
    val detail: String? = null,
    /** Instead of [name] and [detail] where those would be cut. */
    val shortName: String = name,
    val shortDetail: String? = detail,
    val unit: String? = null,
    /** Instead of [unit], one after the other, where the figure has no room beside it. */
    val shorterUnits: List<String> = emptyList(),
    /** [value] is a name, which may be cut. A figure never is. */
    val isName: Boolean = false,
    /** Which way the value was changed. */
    val change: ImageVector? = null,
    val state: ImageVector? = null,
    val alert: TileAlert? = null,
    val mark: CalmMark? = null,
    val asks: TileAsks = TileAsks.NOTHING,
    val onClick: () -> Unit
)

@Immutable
internal sealed interface CalmMark {

    /** A tap adds to the value. */
    data object Add : CalmMark

    /** What a tap does, where "+" would promise too much. */
    data class Words(val text: String) : CalmMark

    /** [share] is what is given or left. With [onClick] it opens the details. */
    data class Progress(val share: Float, val icon: ImageVector, val spoken: String? = null, val onClick: (() -> Unit)? = null) : CalmMark
}

/** How much a tile stands out. Both ranks have the same columns, the same places and a touch target of 48 dp. */
internal enum class TileRank { MAIN, QUIET }

@Composable
@ReadOnlyComposable
internal fun TileRank.height(): Dp = when (this) {
    TileRank.MAIN  -> labelStyle.lineDp + maxOf(figureStyles.first().lineDp, GridSize.mark) + GridSize.tileInset * 2
    TileRank.QUIET -> labelStyle.lineDp * 2 + QUIET_INSET * 2
}

@Composable
internal fun Tile(tile: CalmTile, rank: TileRank, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (color, ink, quiet) = when (tile.asks) {
        TileAsks.NOTHING -> Triple(if (rank == TileRank.MAIN) scheme.surfaceContainer else Color.Transparent, scheme.onSurface, scheme.onSurfaceVariant)
        TileAsks.REVIEW  -> Triple(scheme.secondaryContainer, scheme.onSecondaryContainer, scheme.onSecondaryContainer)
        TileAsks.ACTION  -> Triple(homeColors.act, homeColors.onAct, homeColors.onAct)
    }
    Surface(
        onClick = tile.onClick,
        shape = if (rank == TileRank.MAIN) MaterialTheme.shapes.large else MaterialTheme.shapes.medium,
        color = color,
        contentColor = ink,
        modifier = modifier.height(rank.height()).semantics { role = Role.Button }
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = GridSize.tilePadding)) {
            val room = maxWidth
            Column(Modifier.align(Alignment.CenterStart)) {
                NameLine(tile, room, quiet, ink)
                ValueLine(tile, rank, room, quiet)
            }
        }
    }
}

/** A long line gets smaller, then takes the short name. At last the name is cut, never the time. */
@Composable
private fun NameLine(tile: CalmTile, room: Dp, quiet: Color, ink: Color) {
    val iconSize = labelStyle.fontSize.asDp() * 1.2f
    val icon = if (tile.state == null) 0.dp else iconSize + ICON_GAP
    val base = if (tile.alert == null) labelStyle else labelStyle.copy(fontWeight = FontWeight.Medium)
    val color = if (tile.alert == null) quiet else ink
    val texts = listOf(tile.name to tile.detail, tile.name to tile.shortDetail, tile.shortName to tile.shortDetail).distinct().map { (name, detail) -> name to detail?.let { " · $it" }.orEmpty() }
    val sizes = LABEL_SIZES.map { base.smaller(it) } + labelStyle.smaller(LABEL_SIZES.last()) + labelStyle.smaller(if (LocalDensity.current.fontScale > 1.1f) SMALLEST_LABEL / 1.15f else SMALLEST_LABEL)
    val (text, style) = fitting(texts.flatMap { text -> sizes.map { text to it } }, room - icon) { (text, its) -> listOf(text.first + text.second to its) }
    val (name, detail) = text
    Row(Modifier.height(labelStyle.lineDp), verticalAlignment = Alignment.CenterVertically) {
        if (tile.state != null) Icon(
            imageVector = tile.state,
            contentDescription = null,
            tint = when (tile.alert) {
                TileAlert.WARNING  -> clinicalColors.warning
                TileAlert.CRITICAL -> clinicalColors.critical
                null               -> color
            },
            modifier = Modifier.padding(end = ICON_GAP).size(iconSize)
        )
        Text(name, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (detail.isNotEmpty()) Text(detail, style = style, color = color, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun ValueLine(tile: CalmTile, rank: TileRank, room: Dp, quiet: Color) {
    val small = labelStyle.copy(fontWeight = if (rank == TileRank.MAIN) FontWeight.Normal else FontWeight.Medium)
    val styles = buildList {
        if (rank == TileRank.MAIN) addAll(figureStyles) else add(small)
        if (tile.isName) for (size in LABEL_SIZES.take(2)) add(small.smaller(size))
    }
    val figure = styles.first()
    val changeSize = labelStyle.fontSize.asDp() * 1.15f
    val changeRoom = if (tile.change == null) 0.dp else changeSize + ICON_GAP
    val words = (tile.mark as? CalmMark.Words)?.text.orEmpty()
    val markRoom = when (tile.mark) {
        null              -> 0.dp
        is CalmMark.Words -> GridSize.gap
        else              -> GridSize.mark + 2.dp
    }
    val units = (listOfNotNull(tile.unit) + tile.shorterUnits).map { " $it" }.ifEmpty { listOf("") }
    val base = labelStyle
    val looks = units.flatMap { unit -> styles.flatMap { style -> LABEL_SIZES.map { Triple(style, base.smaller(it), unit) } } }
    val otherwise = if (tile.isName) Triple(styles[1.coerceAtMost(styles.lastIndex)], base, units.first()) else looks.last()
    val (style, unitStyle, unit) = fitting(looks, room - changeRoom - markRoom, otherwise) { listOf(tile.value to it.first, it.third + words to it.second) }
    // Smaller text is lowered to the line the figures of the other tiles stand on.
    val lowered = (figure.fontSize.asDp() - style.fontSize.asDp()) * 0.36f
    Row(
        modifier = Modifier.fillMaxWidth().height(if (rank == TileRank.MAIN) maxOf(figure.lineDp, GridSize.mark) else figure.lineDp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(tile.value, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = (if (tile.isName) Modifier.weight(1f, fill = false) else Modifier).alignByBaseline().offset(y = lowered))
            if (unit.isNotEmpty()) Text(unit, style = unitStyle, color = quiet, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline().offset(y = lowered))
            if (tile.change != null) Icon(tile.change, contentDescription = null, modifier = Modifier.padding(start = ICON_GAP).size(changeSize))
        }
        when (tile.mark) {
            null                 -> Unit
            is CalmMark.Words    -> Text(words, style = unitStyle.copy(fontWeight = FontWeight.Medium), color = MaterialTheme.colorScheme.primary, maxLines = 1, softWrap = false, modifier = Modifier.offset(y = 2.dp))
            CalmMark.Add         -> AddMark(urgent = tile.asks == TileAsks.ACTION)
            is CalmMark.Progress -> ProgressMark(tile.mark, quiet)
        }
    }
}

@Composable
private fun AddMark(urgent: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.size(GridSize.mark).background(if (urgent) homeColors.onAct else scheme.surfaceBright, CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Add, contentDescription = null, tint = if (urgent) homeColors.act else scheme.primary, modifier = Modifier.size(20.dp * GridSize.iconScale))
    }
}

@Composable
private fun ProgressMark(mark: CalmMark.Progress, tint: Color) {
    val opens = if (mark.onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = mark.onClick).semantics { mark.spoken?.let { contentDescription = it } }
    Box(Modifier.size(GridSize.mark).then(opens), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            progress = { mark.share },
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.outlineVariant,
            strokeWidth = 2.5.dp,
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
            modifier = Modifier.fillMaxSize()
        )
        Icon(mark.icon, contentDescription = null, tint = tint, modifier = Modifier.size(15.dp * GridSize.iconScale))
    }
}

/** The first of [styles] in which the parts fit [room] side by side. */
@Composable
private fun <T> fitting(styles: List<T>, room: Dp, otherwise: T = styles.last(), parts: (T) -> List<Pair<String, TextStyle>>): T {
    val measurer = rememberTextMeasurer()
    val roomPx = with(LocalDensity.current) { room.roundToPx() }
    return styles.firstOrNull { style -> parts(style).sumOf { (text, its) -> measurer.measure(text, its, softWrap = false, maxLines = 1).size.width } <= roomPx } ?: otherwise
}

private fun TextStyle.smaller(share: Float) = if (share == 1f) this else copy(fontSize = fontSize * share, letterSpacing = 0.sp)

/** For figures. Only what is too long for the first gets the second. */
internal val figureStyles: List<TextStyle>
    @Composable @ReadOnlyComposable
    get() = with(MaterialTheme.typography) { listOf(titleLarge.steady, titleMedium.steady.copy(fontWeight = FontWeight.Normal)) }

private val LABEL_SIZES = listOf(1f, 0.93f, 0.86f)

/** 11 sp, as the smallest style of Material. Enlarged text may go below it: it is still larger than that. */
private const val SMALLEST_LABEL = 0.79f
private val ICON_GAP = 4.dp
private val QUIET_INSET = 4.dp
