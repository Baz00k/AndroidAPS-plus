package app.aaps.pump.ypsopump.compose

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.pump.ypsopump.R
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class YpsoSettingsViewModelTest {

    private val fixture = PluginFixture()
    private val dateUtil: DateUtil = mock {
        on { dateString(any<Long>()) } doAnswer { Instant.ofEpochMilli(it.arguments[0] as Long).atZone(WARSAW).toLocalDateTime().toString() }
    }
    private val viewModels = ViewModelStore()
    private lateinit var settings: YpsoSettingsViewModel

    init {
        fixture.phoneTime.now = { Instant.parse("2026-12-20T12:00:00Z").toEpochMilli() }
        fixture.phoneTime.zone = { WARSAW }
    }

    /** What the screen's jobs started is joined before the test ends, so none of it outlives Main. */
    private fun settingsTest(body: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        settings = ViewModelProvider.create(viewModels, viewModelFactory {
            initializer { YpsoSettingsViewModel(fixture.plugin, fixture.rh, dateUtil, fixture.phoneTime) }
        })[YpsoSettingsViewModel::class]
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { settings.keyReminder.collect {} }
        try {
            body()
        } finally {
            viewModels.clear()
            settings.viewModelScope.coroutineContext.job.join()
            fixture.stop()
        }
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.shows(expected: KeyReminderState) {
        runCurrent()
        assertThat(settings.keyReminder.value).isEqualTo(expected)
    }

    private val automatic = KeyReminderState(fixture.rh.gs(R.string.ypsopump_key_reminder_automatic, "2026-12-22T00:30"), canSet = true, day = LocalDate.of(2026, 12, 22))

    @Test
    fun `a key with a date shows the automatic day, then the one the user sets, and goes back`() = settingsTest {
        fixture.pairWithKey(createdAt = Instant.parse("2026-11-26T23:30:00Z").toEpochMilli())
        shows(automatic)

        settings.setKeyReminder(LocalDate.of(2026, 12, 24)).join()
        shows(KeyReminderState("2026-12-24T09:00", canSet = true, day = LocalDate.of(2026, 12, 24), clear = fixture.rh.gs(R.string.ypsopump_key_reminder_back_to_automatic)))

        settings.setKeyReminder(null).join()
        shows(automatic)
    }

    @Test
    fun `a key with no date has no reminder until the user sets one, and can lose it again`() = settingsTest {
        val notSet = KeyReminderState(fixture.rh.gs(R.string.ypsopump_key_reminder_not_set), canSet = true)
        fixture.pairWithKey()
        shows(notSet)

        settings.setKeyReminder(LocalDate.of(2026, 12, 24)).join()
        shows(KeyReminderState("2026-12-24T09:00", canSet = true, day = LocalDate.of(2026, 12, 24), clear = fixture.rh.gs(R.string.ypsopump_key_reminder_remove)))

        settings.setKeyReminder(null).join()
        shows(notSet)
    }

    @Test
    fun `nothing can be set with no key, with a rejected one, or while another pump is active`() = settingsTest {
        val noKey = KeyReminderState(fixture.rh.gs(R.string.ypsopump_key_reminder_no_key))
        shows(noKey)

        fixture.pairWithKey(createdAt = Instant.parse("2026-11-26T23:30:00Z").toEpochMilli())
        shows(automatic)
        fixture.pump.expireKey()
        fixture.plugin.getPumpStatus("test")
        shows(noKey)

        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        shows(KeyReminderState(fixture.rh.gs(R.string.ypsopump_not_active_pump)))
    }

    @Test
    fun `a day that could not be stored is said, and the page keeps the one before`() = settingsTest {
        fixture.pairWithKey(createdAt = Instant.parse("2026-11-26T23:30:00Z").toEpochMilli())
        val failures = mutableListOf<String>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { settings.failures.toList(failures) }
        fixture.store.failing = true

        settings.setKeyReminder(LocalDate.of(2026, 12, 24)).join()

        shows(automatic)
        assertThat(failures).containsExactly(fixture.rh.gs(R.string.ypsopump_key_reminder_not_saved))
    }

    private companion object {

        val WARSAW: ZoneId = ZoneId.of("Europe/Warsaw")
    }
}
