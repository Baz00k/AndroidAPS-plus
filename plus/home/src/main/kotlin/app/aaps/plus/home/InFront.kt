package app.aaps.plus.home

import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner

/** [go], but only from the screen in front: the second tap of a double tap meets this one while the next is coming in, and would open it twice. */
@Composable
internal fun <T> onlyInFront(opens: (T) -> Boolean, go: (T) -> Unit): (T) -> Unit {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return { if (!opens(it) || lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) go(it) }
}
