package app.aaps.plus.home

import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.keys.interfaces.NonPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.verify

internal class HomePluginTest : TestBase() {

    @Mock lateinit var rh: ResourceHelper
    @Mock lateinit var preferences: Preferences
    @Mock lateinit var notificationManager: NotificationManager

    @Test
    fun `the settings of home are known before home is opened`() {
        HomePlugin(aapsLogger, rh, preferences, notificationManager)
        val registered = argumentCaptor<List<NonPreferenceKey>> { verify(preferences).registerPreferences(capture()) }.firstValue
        assertThat(registered.map { it.key }).containsExactly("home_bar_actions", "home_graph_lanes", "home_graph_hours", "home_other_forecasts")
    }
}
