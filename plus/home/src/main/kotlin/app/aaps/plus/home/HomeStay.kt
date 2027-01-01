package app.aaps.plus.home

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.ui.compose.dialogs.ElementConfirmationDialog
import app.aaps.ui.compose.manageSheet.ManageViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** What is open on home. It outlives a turn of the phone, which makes the whole screen anew, and ends when home is left. */
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class HomeStayViewModel(context: Context, private val uiInteraction: UiInteraction) : ViewModel() {

    private val application = context.applicationContext as? Application
    private var shown = false
    private var following: Job? = null

    internal var sheet by mutableStateOf<HomeSheet?>(null)

    /** When the scene started for which its sheet was opened, null for the Ongoing scene to start. */
    var sceneOnSheet: Long? = null
        private set

    /** The sheet of the running scene, or of the Ongoing one to start. A scene without a card can only be ended. */
    fun openScene(scene: RunningScene?, refreshCard: () -> Unit, askToEnd: () -> Unit) {
        if (scene?.canChange == false) return askToEnd()
        refreshCard()
        sceneOnSheet = scene?.startedAt
        sheet = HomeSheet.SCENE
    }

    /** Upstream asks to open the alerts whenever its screen resumes, which it also does after a turn. */
    var cameBack = true
        private set

    /** The cancel of a temporary basal or an extended bolus that waits for the user's yes. */
    var question by mutableStateOf<ManageViewModel.SideEffect.ShowConfirmation?>(null)
        private set

    private var resumedAt = SystemClock.elapsedRealtime()

    private val comings = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            resumedAt = SystemClock.elapsedRealtime()
        }

        // To a phone on its side Android first brings the screen back upright and turns it a moment later. That is still the return.
        override fun onActivityPaused(activity: Activity) {
            cameBack = !activity.isChangingConfigurations || cameBack && SystemClock.elapsedRealtime() - resumedAt < RETURN_MS
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    init {
        application?.registerActivityLifecycleCallbacks(comings)
    }

    override fun onCleared() {
        application?.unregisterActivityLifecycleCallbacks(comings)
    }

    /** Followed from here and not from the screen: nobody would hear of a cancel that fails during a turn. */
    fun enter(cancels: Flow<ManageViewModel.SideEffect>) {
        shown = true
        if (following == null) following = viewModelScope.launch {
            cancels.collect { effect ->
                when (effect) {
                    is ManageViewModel.SideEffect.ShowConfirmation -> if (shown) question = effect
                    is ManageViewModel.SideEffect.ShowError        -> uiInteraction.runAlarm(effect.comment, effect.elementType.failedTitle, AlarmSound.BOLUS_ERROR)
                }
            }
        }
    }

    fun answered() {
        question = null
    }

    fun leave() {
        shown = false
        sheet = null
        question = null
    }

    private companion object {

        const val RETURN_MS = 2_000L
    }
}

/** As in upstream's ManageSheetHost. */
private val ElementType.failedTitle: String get() = if (this == ElementType.EXTENDED_BOLUS) "Extended bolus delivery error" else "Temp basal delivery error"

/** In place of upstream's ManageSheetHost, which forgets an open question when the phone is turned. */
@Composable
internal fun CancelQuestion(stay: HomeStayViewModel, manageViewModel: ManageViewModel) {
    LaunchedEffect(stay, manageViewModel) { stay.enter(manageViewModel.sideEffect) }
    OnLeave { stay.leave() }
    val question = stay.question ?: return
    ElementConfirmationDialog(
        elementType = question.elementType,
        lines = question.lines,
        onConfirm = {
            stay.answered()
            manageViewModel.commitCancel(question.bolusId, question.elementType, question.label)
        },
        onDismiss = stay::answered
    )
}

/** When what calls this goes from the screen, but not when the phone is turned. */
@Composable
internal fun OnLeave(action: () -> Unit) {
    val isTurning = isTurning()
    DisposableEffect(Unit) { onDispose { if (!isTurning()) action() } }
}

/** Turned, or made anew for another reason: a new text size, dark at sunset. */
@Composable
internal fun isTurning(): () -> Boolean {
    val activity = LocalActivity.current
    return { activity?.isChangingConfigurations == true }
}
