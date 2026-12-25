package app.aaps.plus.calculator

import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.awaitCancellation

private val ownWindow: Window?
    @Composable get() = (LocalView.current.parent as? DialogWindowProvider)?.window ?: LocalActivity.current?.window

/** Asked of a window by any number of calculators, as one that closes and one that opens overlap. The first asks, the last gives back. */
private class Wish(private val ask: (Window) -> () -> Unit) {

    private class Held(val giveBack: () -> Unit, var by: Int = 0)

    private val held = mutableMapOf<Window, Held>()

    fun take(window: Window) {
        held.getOrPut(window) { Held(ask(window)) }.by++
    }

    fun leave(window: Window) {
        val it = held.getValue(window)
        if (--it.by == 0) {
            held.remove(window)
            it.giveBack()
        }
    }
}

private val noPushingUp = Wish { window ->
    val before = window.attributes.softInputMode
    val rest = before and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()
    window.setSoftInputMode(rest or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
    // Android keeps the last mode when none is asked for. Without one it pushes up a window that holds Compose.
    { window.setSoftInputMode(if (before == rest) rest or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN else before) }
}

private val noStatusBar = Wish { window ->
    val bars = WindowCompat.getInsetsController(window, window.decorView)
    val before = bars.systemBarsBehavior
    bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    bars.hide(WindowInsetsCompat.Type.statusBars());
    {
        bars.show(WindowInsetsCompat.Type.statusBars())
        bars.systemBarsBehavior = before
    }
}

/** The calculator makes room for the keyboard itself. Android would also push the window up, and with it warnings out of sight. */
@Composable
internal fun NoPushingUp() {
    val window = ownWindow ?: return
    LaunchedEffect(window) {
        // Set within the first layout of a new window, as after turning, it is lost.
        withFrameNanos { }
        noPushingUp.take(window)
        try {
            awaitCancellation()
        } finally {
            noPushingUp.leave(window)
        }
    }
}

/** For as long as it is composed, in the window it stands in: a sheet has its own, which would bring the bar back. A swipe from the edge shows it for a moment. */
@Composable
internal fun NoStatusBar() {
    val window = ownWindow ?: return
    DisposableEffect(window) {
        noStatusBar.take(window)
        onDispose { noStatusBar.leave(window) }
    }
}
