package app.aaps.plus.home.shots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RenderNode
import android.media.ImageReader
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private fun ComposeTestRule.windows(): List<View> = onAllNodes(isRoot()).fetchSemanticsNodes().map { (it.root as ViewRootForTest).view.rootView }

internal fun ComposeTestRule.insetOtherWindows(phone: PhoneBars, keyboard: Dp = 0.dp) {
    val others = windows().drop(1)
    if (others.isEmpty()) return
    runOnUiThread { others.forEach { it.insetBars(phone, keyboard) } }
    waitForIdle()
}

/** Sheets, menus and dialogs are windows of their own, which a picture of the screen leaves out. The keyboard lies over all of them. */
internal fun ComposeTestRule.picture(keyboard: Dp = 0.dp): Bitmap {
    val windows = windows()
    val screen = onAllNodes(isRoot())[0].captureToImage().asAndroidBitmap()
    if (windows.size == 1) return screen
    val picture = screen.copy(Bitmap.Config.ARGB_8888, true)
    val canvas = Canvas(picture)
    windows.forEachIndexed { index, window ->
        if (index == 0) return@forEachIndexed
        val layout = window.layoutParams as WindowManager.LayoutParams
        if (layout.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) canvas.drawColor(((layout.dimAmount * 255).toInt() shl 24))
        val content = runOnUiThread { window.drawn() }
        val place = Rect()
        Gravity.apply(layout.gravity, content.width, content.height, Rect(0, 0, screen.width, screen.height), layout.x, layout.y, place)
        canvas.drawBitmap(content, null, place, null)
    }
    val keys = Rect(0, screen.height - (keyboard.value * windows[0].resources.displayMetrics.density).toInt(), screen.width, screen.height)
    canvas.drawBitmap(screen, keys, keys, null)
    return picture
}

/** `captureToImage` would copy the screen again: under Robolectric it does not find other windows. */
private fun View.drawn(): Bitmap {
    val node = RenderNode("window")
    node.setPosition(0, 0, width, height)
    draw(node.beginRecording())
    node.endRecording()
    return ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 1).use { reader ->
        val renderer = HardwareRenderer()
        renderer.setSurface(reader.surface)
        renderer.isOpaque = false
        renderer.setContentRoot(node)
        // Where Android has the light that throws the shadows.
        val density = resources.displayMetrics.density
        renderer.setLightSourceGeometry(width / 2f, 0f, 600 * density, 800 * density)
        renderer.setLightSourceAlpha(0.039f, 0.19f)
        renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
        reader.acquireNextImage().use { image ->
            val plane = image.planes[0]
            val padded = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, height, Bitmap.Config.ARGB_8888)
            padded.copyPixelsFromBuffer(plane.buffer)
            renderer.destroy()
            Bitmap.createBitmap(padded, 0, 0, width, height)
        }
    }
}
