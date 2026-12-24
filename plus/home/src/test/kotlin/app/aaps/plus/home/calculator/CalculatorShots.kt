package app.aaps.plus.home.calculator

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
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import app.aaps.plus.home.shots.Look
import app.aaps.plus.home.shots.Phone
import app.aaps.plus.home.shots.chosenLooks
import app.aaps.plus.home.shots.insetBars
import app.aaps.plus.home.shots.setDevice
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.TimeZone

/** Draws pictures of the calculator for `plus/home/calc-shots`, as `HomeShots` does of home. Does nothing in a normal test run. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class CalculatorShots {

    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun draw() {
        val dir = System.getProperty("shots.dir")
        assumeTrue(dir != null)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val looks = chosenLooks(calculatorVariants.keys, calculatorStates.keys).filter { it.state !in calculatorVariants.getValue(it.variant).skips }
        require(looks.isNotEmpty()) { "The chosen variants cannot show the chosen states." }
        File(dir!!).mkdirs()
        for (look in looks) File(dir, "${look.name}.png").outputStream().use { draw(look).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun draw(look: Look): Bitmap {
        setDevice(look)
        val state = calculatorStates.getValue(look.state)(look.mmol)
        val variant = calculatorVariants.getValue(look.variant)
        val keyboard = if (state.typing == null) 0.dp else keyboardHeight(look.width, look.height)
        return ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    Phone(look, over = { if (state.typing != null) ShotKeyboard(look.dark, keyboard, Modifier.align(Alignment.BottomCenter)) }) {
                        variant.draw(state, CalculatorCallbacks())
                    }
                }
                activity.window.decorView.insetBars(look.phone, keyboard)
            }
            compose.waitForIdle()
            variant.touch(compose, state)
            compose.waitForIdle()
            insetOtherWindows(look, keyboard)
            picture(keyboard)
        }
    }

    private fun windows(): List<View> = compose.onAllNodes(isRoot()).fetchSemanticsNodes().map { (it.root as ViewRootForTest).view.rootView }

    private fun insetOtherWindows(look: Look, keyboard: Dp) {
        val others = windows().drop(1)
        if (others.isEmpty()) return
        compose.runOnUiThread { others.forEach { it.insetBars(look.phone, keyboard) } }
        compose.waitForIdle()
    }

    /** Sheets, menus and dialogs are windows of their own, which a picture of the screen leaves out. The keyboard lies over all of them. */
    private fun picture(keyboard: Dp): Bitmap {
        val windows = windows()
        val screen = compose.onAllNodes(isRoot())[0].captureToImage().asAndroidBitmap()
        if (windows.size == 1) return screen
        val picture = screen.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(picture)
        windows.forEachIndexed { index, window ->
            if (index == 0) return@forEachIndexed
            val layout = window.layoutParams as WindowManager.LayoutParams
            if (layout.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) canvas.drawColor(((layout.dimAmount * 255).toInt() shl 24))
            val content = compose.runOnUiThread { window.drawn() }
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
}
