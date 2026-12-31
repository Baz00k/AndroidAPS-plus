package app.aaps.plus.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

internal enum class HomeSheet { MORE, CUSTOMIZE, INSULIN_ON_BOARD, LOOP, SUPPLIES, ALERTS, SCENE }

/** When the alerts sheet opens and closes by itself. */
@Composable
@Suppress("LongParameterList")
internal fun AlertsSheetRules(sheet: HomeSheet?, onSheet: (HomeSheet?) -> Unit, hasAlerts: Boolean, hasToFix: Boolean, autoShow: Boolean, cameBack: () -> Boolean, onAutoShown: () -> Unit) {
    LaunchedEffect(autoShow) {
        if (autoShow) {
            // The open sheet may hold the Stop of a running bolus.
            if (hasAlerts && sheet == null && cameBack()) onSheet(HomeSheet.ALERTS)
            onAutoShown()
        }
    }
    // Else the sheet would come back by itself with the next one.
    LaunchedEffect(hasAlerts || hasToFix) {
        if (!hasAlerts && !hasToFix && sheet == HomeSheet.ALERTS) onSheet(null)
    }
}
