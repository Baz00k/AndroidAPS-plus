package app.aaps.plus.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlertsSheetRulesTest {

    @get:Rule val compose = createComposeRule()

    private var sheet by mutableStateOf<HomeSheet?>(null)
    private var hasAlerts by mutableStateOf(true)
    private var hasToFix by mutableStateOf(true)
    private var autoShow by mutableStateOf(false)

    private fun show() = compose.setContent { AlertsSheetRules(sheet, { sheet = it }, hasAlerts, hasToFix, autoShow, cameBack = { true }) { autoShow = false } }

    @Test
    fun `the alerts stay open while something is left in them`() {
        sheet = HomeSheet.ALERTS
        show()
        hasAlerts = false
        compose.waitForIdle()
        assertThat(sheet).isEqualTo(HomeSheet.ALERTS)
        hasToFix = false
        compose.waitForIdle()
        assertThat(sheet).isNull()
    }

    @Test
    fun `alerts open by themselves on return, but not over a sheet the user opened`() {
        sheet = HomeSheet.INSULIN_ON_BOARD
        show()
        autoShow = true
        compose.waitForIdle()
        assertThat(sheet).isEqualTo(HomeSheet.INSULIN_ON_BOARD)
        assertThat(autoShow).isFalse()

        sheet = null
        compose.waitForIdle()
        assertThat(sheet).isNull()
        autoShow = true
        compose.waitForIdle()
        assertThat(sheet).isEqualTo(HomeSheet.ALERTS)
    }
}
