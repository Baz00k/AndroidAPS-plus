package app.aaps.pump.ypsopump.compose

import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.pump.PumpHistoryRecord
import app.aaps.core.ui.compose.pump.PumpHistoryType
import app.aaps.core.ui.compose.pump.PumpHistoryUiState
import app.aaps.pump.ypsopump.R
import app.aaps.pump.ypsopump.YpsoPumpPlugin
import app.aaps.pump.ypsopump.history.HistoryPlacing
import app.aaps.pump.ypsopump.history.LedgerRow
import app.aaps.pump.ypsopump.history.RowKey
import app.aaps.pump.ypsopump.history.YpsoHistoryLedger
import app.aaps.pump.ypsopump.protocol.HistoryEvent
import app.aaps.pump.ypsopump.protocol.HistoryRow
import app.aaps.pump.ypsopump.protocol.YpsoDecoding
import app.aaps.pump.ypsopump.protocol.YpsoHistory
import app.aaps.pump.ypsopump.protocol.YpsoLimits
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The event types the screen shows together: every type a row can have is in one family. Types 29 to 32 are in the log by number alone: their meaning is not known. */
enum class YpsoHistoryFamily(@StringRes val title: Int, private val named: List<Int>) {
    BOLUSES(R.string.ypsopump_history_boluses, listOf(19, 2, 1, 3, 17, 18, 29, 30, 31)),
    TEMP_BASALS(R.string.ypsopump_history_temp_basals, listOf(9, 10, 32)),
    STOP_RUN(R.string.ypsopump_history_stop_run, listOf(14)),
    CARTRIDGE(R.string.ypsopump_history_cartridge, listOf(4, 16)),
    CLOCK(R.string.ypsopump_history_clock, listOf(12, 13)),
    DAILY_TOTALS(R.string.ypsopump_history_daily_totals, listOf(HistoryPlacing.DAILY_TOTAL)),

    /** Every type, a byte in the row, that no other family names. */
    OTHER(R.string.ypsopump_history_other, emptyList());

    val types: List<Int> by lazy { if (this == OTHER) (0..0xFF) - entries.flatMap { it.named }.toSet() else named }
}

/** A history row as the screen shows it: [time] as the driver placed it, or the pump's own stamp when it could not. */
data class YpsoHistoryRecord(val key: RowKey, val time: String, val text: String, override val timestamp: Long) : PumpHistoryRecord {

    override val code: Byte get() = 0
    override val value: Double get() = 0.0
    override val bolusType: String get() = ""
    override val stringValue: String get() = text
    override val durationMinutes: Int get() = 0
    override val dailyBasal: Double get() = 0.0
    override val dailyBolus: Double get() = 0.0
    override val alarm: String get() = ""
}

/** The pump's history rows the ledger holds; it reads the pump only on [reload]. */
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class YpsoHistoryViewModel(
    private val plugin: YpsoPumpPlugin,
    private val ledger: YpsoHistoryLedger,
    private val rh: ResourceHelper,
    private val dateUtil: DateUtil,
    private val aapsLogger: AAPSLogger
) : ViewModel() {

    private val types = YpsoHistoryFamily.entries.map { PumpHistoryType(it.ordinal.toByte(), rh.gs(it.title)) }

    private val _uiState = MutableStateFlow(PumpHistoryUiState<YpsoHistoryRecord>(selectedType = types.first(), availableTypes = types))
    val uiState: StateFlow<PumpHistoryUiState<YpsoHistoryRecord>> = _uiState.asStateFlow()

    /** The screen calls this each time it opens: the view model outlives it, and the ledger changes meanwhile. */
    fun open() {
        _uiState.update { it.copy(statusMessage = "") }
        viewModelScope.launch { load() }
    }

    fun selectType(type: PumpHistoryType) {
        _uiState.update { it.copy(selectedType = type, records = emptyList()) }
        viewModelScope.launch { load() }
    }

    fun reload() {
        if (_uiState.value.isLoading) return
        _uiState.update { it.copy(isLoading = true, statusMessage = "") }
        viewModelScope.launch {
            val read = plugin.readHistoryNow()
            load()
            _uiState.update { it.copy(isLoading = false, statusMessage = if (read) "" else rh.gs(R.string.ypsopump_history_not_read_now)) }
        }
    }

    private suspend fun load() {
        val family = YpsoHistoryFamily.entries[_uiState.value.selectedType?.type?.toInt() ?: 0]
        val serial = plugin.identity?.serial
        val records = if (serial == null) emptyList() else withContext(Dispatchers.IO) { ledger.ofTypes(serial, family.types).map(::record) }
        _uiState.update { if (it.selectedType?.type?.toInt() == family.ordinal) it.copy(records = records) else it }
    }

    private fun record(row: LedgerRow) = YpsoHistoryRecord(
        key = row.key,
        time = row.time?.let(dateUtil::dateAndTimeString) ?: rh.gs(R.string.ypsopump_history_time_unknown, row.row.pumpWallClock.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM))),
        text = text(row.row),
        timestamp = row.time ?: 0L
    )

    private fun text(row: HistoryRow): String = when (val event = (YpsoHistory.classify(row) as? YpsoDecoding.Ok)?.value) {
        is HistoryEvent.StandardBolusDone    -> rh.gs(R.string.ypsopump_history_bolus, units(event.deliveredCentiUnits))
        is HistoryEvent.ExtendedBolusDone    -> rh.gs(R.string.ypsopump_history_extended, units(event.deliveredCentiUnits), event.elapsedMinutes)
        is HistoryEvent.CombinationBolusDone -> rh.gs(R.string.ypsopump_history_combination, units(event.deliveredCentiUnits), units(event.immediateCentiUnits), event.minutes)
        is HistoryEvent.BolusRunning         -> running(row)
        is HistoryEvent.TempBasalStarted     -> rh.gs(R.string.ypsopump_history_temp_basal_started, event.percent, event.requestedMinutes)
        is HistoryEvent.TempBasalEnded       -> rh.gs(R.string.ypsopump_history_temp_basal_ended, event.percent, event.elapsedMinutes)
        HistoryEvent.PumpStopped             -> rh.gs(R.string.ypsopump_history_stopped)
        HistoryEvent.PumpRunning             -> rh.gs(R.string.ypsopump_history_running)
        is HistoryEvent.DateSet              -> rh.gs(R.string.ypsopump_history_date_set, event.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)))
        is HistoryEvent.TimeSet              -> rh.gs(R.string.ypsopump_history_time_set, event.time.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM)))
        HistoryEvent.PrimingFinished         -> if (row.value1 <= YpsoLimits.HISTORY_MAX_CENTI_UNITS) rh.gs(R.string.ypsopump_history_priming, units(row.value1)) else unknown(row)
        HistoryEvent.RewindFinished          -> rh.gs(R.string.ypsopump_history_rewind)
        is HistoryEvent.ProgramChanged       -> rh.gs(R.string.ypsopump_history_program, event.program.name)
        else                                 -> if (row.type == HistoryPlacing.DAILY_TOTAL && row.value2 == 0 && row.value3 == 0) rh.gs(R.string.ypsopump_history_daily_total, units(row.value1)) else unknown(row)
    }

    private fun running(row: HistoryRow): String = with(row) {
        val amount = value1 <= YpsoLimits.HISTORY_MAX_CENTI_UNITS
        when {
            type == 19 && amount && value2 == 0 && value3 == 0                                    -> rh.gs(R.string.ypsopump_history_bolus_running, units(value1))
            type == 1 && amount && value2 <= YpsoLimits.HISTORY_MAX_MINUTES && value3 == 0        -> rh.gs(R.string.ypsopump_history_extended_running, units(value1), value2)
            type == 17 && amount && value2 <= value1 && value3 <= YpsoLimits.HISTORY_MAX_MINUTES -> rh.gs(R.string.ypsopump_history_combination_running, units(value1), units(value2), value3)
            else                                                                                  -> unknown(row)
        }
    }

    private fun unknown(row: HistoryRow): String {
        aapsLogger.info(LTag.PUMP, "YpsoPump history row shown as unknown: $row")
        return rh.gs(R.string.ypsopump_history_unknown)
    }

    private fun units(centiUnits: Int): Double = centiUnits / 100.0
}
