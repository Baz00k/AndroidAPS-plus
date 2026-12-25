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

/** The calculator makes room for the keyboard itself. Android would also push the window up, and with it warnings out of sight. */
@Composable
internal fun NoPushingUp() {
    val window = ownWindow ?: return
    LaunchedEffect(window) {
        // Set within the first layout of a new window, as after turning, it is lost.
        withFrameNanos { }
        val before = window.attributes.softInputMode
        val rest = before and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()
        try {
            window.setSoftInputMode(rest or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            awaitCancellation()
        } finally {
            // Android keeps the last mode when none is asked for. Without one it pushes up a window that holds Compose.
            window.setSoftInputMode(if (before == rest) rest or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN else before)
        }
    }
}

/** For as long as it is composed, in the window it stands in: a sheet has its own, which would bring the bar back. A swipe from the edge shows it for a moment. */
@Composable
internal fun NoStatusBar() {
    val view = LocalView.current
    val window = ownWindow ?: return
    DisposableEffect(window) {
        val bars = WindowCompat.getInsetsController(window, view)
        val before = bars.systemBarsBehavior
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.statusBars())
        onDispose {
            bars.show(WindowInsetsCompat.Type.statusBars())
            bars.systemBarsBehavior = before
        }
    }
}
