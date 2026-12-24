package app.aaps.plus.home.calculator

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** As Gboard's on the emulator, with the strip of the gesture bar: 338 of 915 dp, 304 of 800 dp. On its side it is a guess. */
internal fun keyboardHeight(width: Int, height: Int): Dp = when {
    width > height -> if (height < 400) 200.dp else 224.dp
    height < 860   -> 304.dp
    else           -> 338.dp
}

private class KeyboardColors(val page: Color, val key: Color, val otherKey: Color, val ink: Color, val quiet: Color)

private val lightKeyboard = KeyboardColors(Color(0xFFECEDF6), Color.White, Color(0xFFDAE1F9), Color(0xFF2D3038), Color(0xFFA5A7AF))
private val darkKeyboard = KeyboardColors(Color(0xFF1B1C22), Color(0xFF36373E), Color(0xFF3E4759), Color(0xFFE3E2E9), Color(0xFF73757D))

/** Android's number keyboard. It is only a picture: nothing can be tapped. */
@Composable
internal fun ShotKeyboard(dark: Boolean, height: Dp, modifier: Modifier = Modifier) {
    val colors = if (dark) darkKeyboard else lightKeyboard
    val low = height < 260.dp
    Column(modifier.fillMaxWidth().height(height).background(colors.page).windowInsetsPadding(WindowInsets.displayCutout)) {
        Row(Modifier.fillMaxWidth().height(if (low) 36.dp else 48.dp).padding(horizontal = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Symbol(Icons.Filled.GridView, colors.ink)
            Symbol(Icons.Filled.EmojiEmotions, colors.quiet)
            Text("GIF", color = colors.quiet, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Symbol(Icons.Filled.ContentPaste, colors.ink)
            Symbol(Icons.Filled.Settings, colors.ink)
            Symbol(Icons.Outlined.Palette, colors.ink)
            Symbol(Icons.Filled.MicOff, colors.quiet)
        }
        Column(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 4.dp, vertical = 4.dp), Arrangement.spacedBy(if (low) 4.dp else 6.dp)) {
            val others = listOf("–", Icons.Filled.SpaceBar, Icons.AutoMirrored.Outlined.Backspace, Icons.Filled.Check)
            listOf("123", "456", "789", ",0.").forEachIndexed { index, digits ->
                Row(Modifier.fillMaxWidth().weight(1f), Arrangement.spacedBy(4.5.dp)) {
                    for (digit in digits) Key(digit.toString(), colors.key, colors.ink, low, Modifier.weight(1f))
                    Key(others[index], colors.otherKey, colors.ink, low, Modifier.weight(1f))
                }
            }
        }
        Row(Modifier.fillMaxWidth().height(if (low) 24.dp else 50.dp).padding(horizontal = 49.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Symbol(Icons.Filled.KeyboardArrowDown, colors.ink)
            Symbol(Icons.Filled.Language, colors.ink)
        }
    }
}

@Composable
private fun Key(face: Any, color: Color, ink: Color, low: Boolean, modifier: Modifier) = Box(modifier.fillMaxHeight().background(color, CircleShape), contentAlignment = Alignment.Center) {
    if (face is ImageVector) Symbol(face, ink) else Text(face.toString(), color = ink, fontSize = if (low) 20.sp else 26.sp)
}

@Composable
private fun Symbol(icon: ImageVector, tint: Color) = Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
