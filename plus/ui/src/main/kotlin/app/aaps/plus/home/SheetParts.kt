package app.aaps.plus.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.stringResource as upstreamString

/**
 * A sheet of home's own, whose header stays while [content] scrolls. It and its rows are one tone stronger than the page
 * and its tiles, because in the dark theme a sheet in the color of the page would have no edge.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheetFrame(title: String, onDismiss: () -> Unit, headerAction: @Composable RowScope.() -> Unit = {}, hasHandle: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = scheme.surfaceContainerLow,
        contentColor = scheme.onSurface,
        dragHandle = if (hasHandle) ({ BottomSheetDefaults.DragHandle() }) else null
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = HomeGrid.margin + HomeGrid.tilePadding, end = 4.dp, bottom = if (isBigText) 8.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, style = figureStyle.copy(fontSize = largeText(22, 0.5f)), modifier = Modifier.weight(1f).semantics { heading() })
            headerAction()
            IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = upstreamString(CoreUiStrings.close)) }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = HomeGrid.margin, end = HomeGrid.margin, top = 4.dp, bottom = HomeGrid.margin),
            content = content
        )
    }
}

@Composable
fun SheetHeading(text: String) = Text(
    text = text,
    style = labelStyle.copy(fontWeight = FontWeight.Medium),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier
        .padding(start = HomeGrid.tilePadding, end = HomeGrid.tilePadding, top = 20.dp, bottom = 8.dp)
        .semantics { heading() }
)

/** Items that belong together: small gaps between them, and the corners of a tile only around all of them. */
@Composable
fun SheetGroup(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large), verticalArrangement = Arrangement.spacedBy(SheetGap), content = content)

@Composable
fun SheetItem(modifier: Modifier = Modifier, contentColor: Color = MaterialTheme.colorScheme.onSurface, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    if (onClick == null) Surface(modifier.fillMaxWidth(), ItemShape, color, contentColor, content = content)
    else Surface(onClick, modifier.fillMaxWidth().semantics { role = Role.Button }, shape = ItemShape, color = color, contentColor = contentColor, content = content)
}

@Composable
fun ItemRow(modifier: Modifier = Modifier, minHeight: Dp = 56.dp, content: @Composable RowScope.() -> Unit) = Row(
    modifier = modifier.fillMaxWidth().heightIn(min = minHeight).padding(horizontal = HomeGrid.tilePadding, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(HomeGrid.tilePadding),
    content = content
)

@Composable
fun ItemIcon(icon: ImageVector, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp * HomeGrid.iconScale))

@Composable
fun ItemText(name: String, detail: String?, modifier: Modifier = Modifier, quiet: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    ItemText(AnnotatedString(name), detail, modifier, quiet)

@Composable
fun ItemText(name: AnnotatedString, detail: String?, modifier: Modifier = Modifier, quiet: Color = MaterialTheme.colorScheme.onSurfaceVariant) = Column(modifier) {
    Text(name, style = nameStyle)
    if (!detail.isNullOrEmpty()) Text(detail, style = labelStyle, color = quiet)
}

val nameStyle: TextStyle
    @Composable @ReadOnlyComposable
    get() = MaterialTheme.typography.bodyLarge.copy(lineHeight = 1.3.em, letterSpacing = 0.em, fontFeatureSettings = "tnum")

/** As narrow as its text, so that several under each other end at one edge. */
@Composable
fun WordButton(text: String, modifier: Modifier = Modifier, spoken: String = text, icon: ImageVector? = null, style: TextStyle = labelStyle, onClick: () -> Unit) =
    TextButton(onClick, modifier.widthIn(min = 1.dp), contentPadding = PaddingValues(horizontal = HomeGrid.tilePadding)) {
        if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(20.dp))
        Text(text, style = style.copy(fontWeight = FontWeight.Medium), modifier = if (spoken == text) Modifier else Modifier.clearAndSetSemantics { contentDescription = spoken })
    }

val SheetGap = 2.dp
private val ItemShape = RoundedCornerShape(4.dp)
