package app.aaps.plus.calculator

import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.first

/** Where one window is typed in. Turning the phone makes every field anew, and puts the cursor back by this. */
@Stable
internal class FieldInUse(field: TypedField? = null, var selection: TextRange = TextRange.Zero, var keyboard: Boolean = false, val restored: Boolean = false) {

    var field by mutableStateOf(field)

    /** Until its new field has the focus again. */
    var returning = restored && field != null

    /** Before the fields stand elsewhere and are made anew, with or without a new activity. */
    fun turn() {
        returning = field != null
    }

    fun returnsTo(field: TypedField) = returning && this.field == field

    fun onFocus(field: TypedField, has: Boolean) {
        if (has) {
            returning = false
            this.field = field
        } else if (this.field == field && !returning) this.field = null
    }

    companion object {

        val Saver = listSaver<FieldInUse, Any>(
            save = { listOf(it.field?.name.orEmpty(), it.selection.start, it.selection.end, it.keyboard) },
            restore = { (field, start, end, keyboard) -> FieldInUse(TypedField.entries.find { it.name == field }, TextRange(start as Int, end as Int), keyboard as Boolean, restored = true) }
        )
    }
}

internal val LocalFieldInUse = compositionLocalOf { FieldInUse() }

/** Has to stand before the fields that another [arrangement] makes anew. */
@Composable
internal fun FieldInUse.KeepField(arrangement: Any, isIn: (TypedField) -> Boolean = { true }) {
    val last = remember { arrayOf(arrangement) }
    if (last[0] != arrangement) {
        last[0] = arrangement
        if (field?.let(isIn) == true) turn()
    }
}

/** From the first moment on in which it opens or closes. One that floats takes no room. */
@OptIn(ExperimentalLayoutApi::class)
internal val isKeyboardOpen: Boolean
    @Composable get() = WindowInsets.imeAnimationTarget.getBottom(LocalDensity.current) > 0

/** Returns when the keyboard has come to rest where it will stand. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun rememberKeyboardRest(): suspend () -> Unit {
    val now = WindowInsets.ime
    val target = WindowInsets.imeAnimationTarget
    val density = LocalDensity.current
    return remember(now, target, density) { { snapshotFlow { now.getBottom(density) == target.getBottom(density) }.first { it } } }
}

/** The keyboard moves the dose button: its ✓ lies where the button lands. */
@Composable
internal fun OnKeyboardMoved(moved: () -> Unit) {
    val open = isKeyboardOpen
    val before = remember { booleanArrayOf(open) }
    val rest = rememberKeyboardRest()
    val tell by rememberUpdatedState(moved)
    LaunchedEffect(open) {
        if (before[0] == open) return@LaunchedEffect
        before[0] = open
        tell()
        rest()
        tell()
    }
}

/** Turning closes the keyboard too, which is not what the user did. */
@Composable
internal fun KeepKeyboard(inUse: FieldInUse) {
    val open = isKeyboardOpen
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val seen = remember(inUse) { booleanArrayOf(false) }
    LaunchedEffect(inUse, open) {
        if (open) seen[0] = true
        if (seen[0] && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) inUse.keyboard = open
    }
}

/** Compose forbids the full-screen text entry only with a flag that a keyboard may ignore. It would cover the dose. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun WithoutFullScreenEntry(content: @Composable () -> Unit) = InterceptPlatformTextInput({ request, next ->
    next.startInputMethod(PlatformTextInputMethodRequest { info -> request.createInputConnection(info).also { info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI } })
}, content)
