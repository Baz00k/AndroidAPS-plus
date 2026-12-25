package app.aaps.plus.calculator

import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.aaps.core.data.ui.ConfirmationLine
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.dialogs.toAnnotatedString
import app.aaps.core.ui.compose.htmlToAnnotatedString
import app.aaps.core.ui.compose.icons.IcCalculator
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import app.aaps.core.ui.compose.stringResource as upstreamString

/**
 * How long a dialog can have been read. An alarm or another dialog can stand over it: the second tap of a double tap on that one
 * would press what lies below.
 */
internal class ReadingTime(private val clock: TimeSource) {

    private var since: TimeMark? = null

    /** Without the focus of its window it is behind something, and starts anew. */
    fun onFocus(has: Boolean) {
        since = if (has) since ?: clock.markNow() else null
    }

    val isEnough: Boolean get() = (since?.elapsedNow() ?: Duration.ZERO) >= DoseFlow.DOUBLE_TAP_MS.milliseconds
}

/** Belongs into the dialog, which has a window of its own. Not from Compose, which can miss a focus that is lost and back within a frame. */
@Composable
private fun WatchFocus(time: ReadingTime) {
    val view = LocalView.current
    DisposableEffect(view, time) {
        val observer = view.viewTreeObserver
        val listener = ViewTreeObserver.OnWindowFocusChangeListener(time::onFocus)
        time.onFocus(view.hasWindowFocus())
        observer.addOnWindowFocusChangeListener(listener)
        onDispose { (if (observer.isAlive) observer else view.viewTreeObserver).removeOnWindowFocusChangeListener(listener) }
    }
}

/**
 * Looks like upstream's `OkCancelDialog`. OK does nothing before there was time to read, and lines that do not fit scroll. It is
 * not sent to upstream's dialog host: behind an alarm it could come late there or never.
 */
@Composable
internal fun Confirmation(lines: List<ConfirmationLine>, closeAt: TimeMark, tint: Color, onOk: () -> Unit, onCancel: () -> Unit, clock: TimeSource = TimeSource.Monotonic) {
    val cancel by rememberUpdatedState(onCancel)
    LaunchedEffect(closeAt) {
        delay(-closeAt.elapsedNow())
        cancel()
    }
    val time = remember(closeAt, clock) { ReadingTime(clock) }
    AlertDialog(
        onDismissRequest = onCancel,
        icon = { Icon(IcCalculator, contentDescription = null, tint = tint, modifier = Modifier.size(48.dp)) },
        title = { Title() },
        text = {
            WatchFocus(time)
            Box(Modifier.fading(rememberScrollState(), page = AlertDialogDefaults.containerColor)) { Text(lines.toAnnotatedString(primaryColor = tint), Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
        },
        confirmButton = { TextButton({ if (time.isEnough) onOk() }) { Text(upstreamString(CoreUiStrings.ok)) } },
        dismissButton = { TextButton(onCancel) { Text(upstreamString(CoreUiStrings.cancel)) } },
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false)
    )
}

/** Looks like upstream's `OkDialog`, and cannot be closed unread either. */
@Composable
internal fun Told(message: String, onRead: () -> Unit, clock: TimeSource = TimeSource.Monotonic) {
    val time = remember(message, clock) { ReadingTime(clock) }
    val close = { if (time.isEnough) onRead() }
    AlertDialog(
        onDismissRequest = close,
        title = { Title() },
        text = {
            WatchFocus(time)
            Box(Modifier.fading(rememberScrollState(), page = AlertDialogDefaults.containerColor)) { Text(message.htmlToAnnotatedString()) }
        },
        confirmButton = { TextButton(close) { Text(upstreamString(CoreUiStrings.ok)) } },
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true)
    )
}

@Composable
private fun Title() = Text(upstreamString(CoreUiStrings.boluswizard), Modifier.fillMaxWidth().semantics { heading() }, textAlign = TextAlign.Center)
