package app.aaps.plus.home.shots.variants.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.aaps.plus.home.color
import app.aaps.plus.home.icon
import app.aaps.plus.home.largeText
import app.aaps.plus.home.shots.variants.grid.GridSize
import app.aaps.plus.home.shots.variants.grid.isLargeText
import app.aaps.plus.home.shots.variants.grid.labelStyle
import app.aaps.plus.home.shots.variants.grid.steady

/**
 * A sheet of home's, with the margins and type of home itself. It and its rows are one step stronger in tone
 * than the page and its tiles: in dark mode a sheet with the page color would have no edge. In the
 * pictures it lies on a scrim of its own.
 */
@Composable
internal fun CalmSheet(title: String, onDismiss: () -> Unit, headerAction: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(scheme.scrim.copy(alpha = 0.32f)).statusBarsPadding().padding(top = 20.dp), contentAlignment = Alignment.BottomCenter) {
        Surface(shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), color = scheme.surfaceContainerLow, contentColor = scheme.onSurface, modifier = Modifier.fillMaxWidth()) {
            Column {
                Box(Modifier.padding(top = 12.dp, bottom = 8.dp).align(Alignment.CenterHorizontally).size(32.dp, 4.dp).background(scheme.outline, CircleShape))
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = SheetSize.textStart, end = 4.dp, bottom = if (isLargeText) 8.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleLarge.steady.copy(fontSize = largeText(22, 0.5f)), modifier = Modifier.weight(1f).semantics { heading() })
                    headerAction()
                    IconButton(onDismiss) { Icon(Icons.Filled.Close, contentDescription = null) }
                }
                Column(
                    Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = GridSize.margin).padding(top = 4.dp).navigationBarsPadding().padding(bottom = GridSize.margin),
                    content = content
                )
            }
        }
    }
}

internal object SheetSize {

    /** All text begins where the text of home's tiles does. */
    val textStart = GridSize.margin + GridSize.tilePadding
    val inGroup = 2.dp
    val inner = RoundedCornerShape(4.dp)
}

@Composable
internal fun Heading(text: String) = Text(
    text = text,
    style = labelStyle.copy(fontWeight = FontWeight.Medium),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(start = GridSize.tilePadding, end = GridSize.tilePadding, top = 20.dp, bottom = 8.dp).semantics { heading() }
)

internal val itemColor: Color
    @Composable get() = MaterialTheme.colorScheme.surfaceContainerHigh

/** Rows that belong together: small gaps instead of lines, and the corners of a tile only around all of them. */
@Composable
internal fun Group(content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large), verticalArrangement = Arrangement.spacedBy(SheetSize.inGroup), content = content)

@Composable
internal fun GroupItem(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, contentColor: Color = MaterialTheme.colorScheme.onSurface, content: @Composable () -> Unit) {
    val color = itemColor
    if (onClick == null) Surface(modifier.fillMaxWidth(), SheetSize.inner, color, contentColor, content = content)
    else Surface(onClick, modifier.fillMaxWidth().semantics { role = Role.Button }, shape = SheetSize.inner, color = color, contentColor = contentColor, content = content)
}

@Composable
internal fun ItemRow(minHeight: Dp = 56.dp, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Row(
    modifier = modifier.fillMaxWidth().heightIn(min = minHeight).padding(horizontal = GridSize.tilePadding, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(GridSize.tilePadding),
    content = content
)

@Composable
internal fun ItemIcon(icon: ImageVector, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) = Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(GridSize.icon))

@Composable
internal fun RowScope.ItemText(name: String, detail: String?, quiet: Color = MaterialTheme.colorScheme.onSurfaceVariant) = Column(Modifier.weight(1f)) {
    Text(name, style = nameStyle)
    if (!detail.isNullOrEmpty()) Text(detail, style = labelStyle, color = quiet)
}

/** As in Android's lists. */
internal val nameStyle: TextStyle
    @Composable get() = MaterialTheme.typography.bodyLarge.copy(lineHeight = 1.3.em, letterSpacing = 0.em)

/** As narrow as its text, so that several under each other end at one edge. */
@Composable
internal fun WordButton(text: String, modifier: Modifier = Modifier, spoken: String = text, onClick: () -> Unit) =
    TextButton(onClick, contentPadding = PaddingValues(horizontal = GridSize.tilePadding), modifier = modifier.widthIn(min = 1.dp).semantics { contentDescription = spoken }) {
        Text(text, style = labelStyle.copy(fontWeight = FontWeight.Medium))
    }
