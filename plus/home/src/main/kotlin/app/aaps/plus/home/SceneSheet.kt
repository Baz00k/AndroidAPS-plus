package app.aaps.plus.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.aaps.core.interfaces.scenes.SceneChange
import app.aaps.ui.compose.scenesSheet.SceneCardState
import app.aaps.ui.compose.scenesSheet.ScenesBottomSheet
import app.aaps.ui.compose.scenesSheet.ScenesViewModel
import kotlinx.coroutines.delay

/**
 * Upstream's sheet with nothing but its card: of the scene that started at [startedAt], or of the Ongoing one when none
 * runs. It closes when that changes. Else the steps made for one scene would go to the next, or start one.
 */
@Composable
@Suppress("LongParameterList")
internal fun SceneSheet(
    stay: HomeStayViewModel,
    card: SceneCardState?,
    startedAt: Long?,
    scenesViewModel: ScenesViewModel,
    onApply: (SceneChange) -> Unit,
    onEnd: () -> Unit,
    onEditScenes: () -> Unit
) {
    if (stay.sheet != HomeSheet.SCENE) return
    val holds = card != null && stay.sceneOnSheet == startedAt
    LaunchedEffect(holds) { if (!holds) stay.sheet = null }
    // Upstream makes the card anew a moment after the scene starts or ends.
    if (!holds || card.ongoing != (startedAt == null)) return
    ScenesBottomSheet(
        onDismiss = { stay.sheet = null },
        automationItems = emptyList(),
        onItemClick = {},
        onEditScenesClick = onEditScenes,
        sceneCard = card,
        formatTarget = scenesViewModel::formatTarget,
        formatTime = scenesViewModel::formatTime,
        now = scenesViewModel::now,
        onApplySceneChange = onApply,
        onEndScene = onEnd
    )
}

/** Turns true at [end]. The clock of home ticks every 30 s, and upstream marks the end of a scene a moment late. */
@Composable
internal fun isOver(end: Long?, now: () -> Long): Boolean {
    var over by remember(end) { mutableStateOf(end != null && now() >= end) }
    LaunchedEffect(end) {
        if (end == null) return@LaunchedEffect
        while (now() < end) delay(end - now())
        over = true
    }
    return over
}
