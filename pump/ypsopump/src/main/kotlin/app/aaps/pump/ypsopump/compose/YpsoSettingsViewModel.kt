package app.aaps.pump.ypsopump.compose

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.pump.tickerFlow
import app.aaps.pump.ypsopump.R
import app.aaps.pump.ypsopump.YpsoPumpPlugin
import app.aaps.pump.ypsopump.clock.PhoneTime
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate

/** [day] is the day the reminder comes. [clear] is the text of the way back from a day the user set. */
@Immutable
data class KeyReminderState(val text: String, val canSet: Boolean = false, val day: LocalDate? = null, val clear: String? = null)

@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class YpsoSettingsViewModel(
    private val plugin: YpsoPumpPlugin,
    private val rh: ResourceHelper,
    private val dateUtil: DateUtil,
    private val phoneTime: PhoneTime
) : ViewModel() {

    private val changes = MutableStateFlow(0)

    private val _failures = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val failures: SharedFlow<String> = _failures

    val keyReminder: StateFlow<KeyReminderState> =
        combine(plugin.driver.paired, plugin.driver.problem, plugin.driver.reading, changes, tickerFlow(60_000L)) { _, _, _, _, _ -> build() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), build())

    fun today(): LocalDate = dayOf(phoneTime.now())

    /** Null goes back to the automatic day, or to no reminder when the key's date is not known. */
    fun setKeyReminder(day: LocalDate?): Job = viewModelScope.launch(Dispatchers.IO) {
        if (!plugin.driver.setKeyReminderDay(day)) _failures.tryEmit(rh.gs(R.string.ypsopump_key_reminder_not_saved))
        changes.update { it + 1 }
    }

    private fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(phoneTime.zone()).toLocalDate()

    private fun build(): KeyReminderState {
        val driver = plugin.driver
        if (!plugin.isEnabled()) return KeyReminderState(rh.gs(R.string.ypsopump_not_active_pump))
        if (!driver.hasKey) return KeyReminderState(rh.gs(R.string.ypsopump_key_reminder_no_key))
        val at = driver.keyReminderAt ?: return KeyReminderState(rh.gs(R.string.ypsopump_key_reminder_not_set), canSet = true)
        val date = dateUtil.dateString(at)
        if (driver.keyReminderDay == null) return KeyReminderState(rh.gs(R.string.ypsopump_key_reminder_automatic, date), canSet = true, day = dayOf(at))
        val clear = if (driver.keyCreatedAt != null) R.string.ypsopump_key_reminder_back_to_automatic else R.string.ypsopump_key_reminder_remove
        return KeyReminderState(date, canSet = true, day = dayOf(at), clear = rh.gs(clear))
    }
}
