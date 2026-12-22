package app.aaps.pump.ypsopump.compose

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.ScreenAction
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.pump.PumpCommunicationStatus
import app.aaps.core.ui.compose.pump.PumpInfoRow
import app.aaps.core.ui.compose.pump.PumpOverviewUiState
import app.aaps.core.ui.compose.pump.StatusBanner
import app.aaps.core.ui.compose.pump.tickerFlow
import app.aaps.pump.ypsopump.R
import app.aaps.pump.ypsopump.YpsoPumpPlugin
import app.aaps.pump.ypsopump.clock.ClockPart
import app.aaps.pump.ypsopump.driver.YpsoKeyAge
import app.aaps.pump.ypsopump.driver.YpsoProblem
import app.aaps.pump.ypsopump.history.YpsoHistorySync
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.Reservoir
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToLong
import app.aaps.core.interfaces.R as InterfacesR
import app.aaps.core.ui.R as CoreUiR
import app.aaps.pump.ypsopump.clock.PhoneTime

enum class YpsoOverviewEvent { PAIR, IMPORT_KEY, BOND_AGAIN, CONFIRM_UNPAIR, CONFIRM_SET_TIME, CONFIRM_SET_DATE, HISTORY }

/** What a set of the pump's clock would do, as the user confirms it; [dateToo] when the result lies on another date than the phone's. */
data class ClockQuestion(val message: String, val dateToo: String?)

@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class YpsoOverviewViewModel(
    private val plugin: YpsoPumpPlugin,
    private val rh: ResourceHelper,
    private val commandQueue: CommandQueue,
    private val dateUtil: DateUtil,
    private val ch: ConcentrationHelper,
    private val pumpSync: PumpSync,
    private val phoneTime: PhoneTime,
    rxBus: RxBus
) : ViewModel() {

    private val _events = MutableSharedFlow<YpsoOverviewEvent>(extraBufferCapacity = 5)
    val events: SharedFlow<YpsoOverviewEvent> = _events

    private val _failures = MutableSharedFlow<String>(extraBufferCapacity = 5)

    /** Why a clock set the user confirmed did not succeed. */
    val failures: SharedFlow<String> = _failures

    private val communicationStatus = PumpCommunicationStatus(rxBus, commandQueue, rh, viewModelScope)

    val uiState: StateFlow<PumpOverviewUiState> =
        combine(
            listOf(plugin.driver.paired, plugin.driver.reading, plugin.driver.problem, plugin.driver.firmware, plugin.removing, plugin.lastBolusTime, plugin.lastBolusAmount, communicationStatus.refreshTrigger, tickerFlow(60_000L))
        ) { build(pumpSync.expectedPumpState().extendedBolus) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), build(null))

    fun unpair() {
        plugin.removePump()
    }

    fun clockQuestion(part: ClockPart): ClockQuestion {
        val phone = LocalDateTime.ofInstant(Instant.ofEpochMilli(phoneTime.now()), phoneTime.zone())
        val pump = plugin.driver.basal.pumpWallClock()
        val after = pump?.let { if (part == ClockPart.TIME) it.toLocalDate().atTime(phone.toLocalTime()) else phone.toLocalDate().atTime(it.toLocalTime()) }
        val afterText = after?.format(CLOCK) ?: when (part) {
            ClockPart.TIME -> rh.gs(R.string.ypsopump_clock_after_time_unknown, phone.format(TIME))
            ClockPart.DATE -> rh.gs(R.string.ypsopump_clock_after_date_unknown, phone.format(DATE))
        }
        val message = rh.gs(
            if (part == ClockPart.TIME) R.string.ypsopump_clock_confirm_time else R.string.ypsopump_clock_confirm_date,
            pump?.format(CLOCK) ?: rh.gs(R.string.ypsopump_clock_not_read_yet), phone.format(CLOCK), afterText
        )
        return ClockQuestion(message, rh.gs(R.string.ypsopump_clock_set_date_too).takeIf { after != null && after.toLocalDate() != phone.toLocalDate() })
    }

    fun setClock(part: ClockPart) {
        viewModelScope.launch {
            val result = plugin.setClock(part)
            if (!result.success) _failures.tryEmit(result.comment)
        }
    }

    private fun clockRow(): PumpInfoRow? {
        val pump = plugin.driver.basal.pumpWallClock() ?: return null
        val ahead = YpsoHistorySync.clockAheadMillis(pump, phoneTime.now(), phoneTime.zone())
        val minutes = (ahead / 60_000.0).roundToLong()
        val value = when {
            minutes > 0 -> rh.gs(R.string.ypsopump_pump_clock_ahead, pump.format(CLOCK), minutes)
            minutes < 0 -> rh.gs(R.string.ypsopump_pump_clock_behind, pump.format(CLOCK), abs(minutes))
            else        -> pump.format(CLOCK)
        }
        return PumpInfoRow(rh.gs(R.string.ypsopump_pump_clock), value, if (YpsoHistorySync.isClockOff(ahead)) StatusLevel.WARNING else StatusLevel.NORMAL)
    }

    private fun build(extendedBolus: PumpSync.PumpState.ExtendedBolus?): PumpOverviewUiState {
        val driver = plugin.driver
        val active = plugin.isEnabled()
        val removing = plugin.removing.value
        val paired = if (active) driver.address != null else plugin.identity != null
        val reading = driver.reading.value
        val status = reading?.status
        val problem = driver.problem.value
        val rows = if (!paired) emptyList() else buildList {
            add(PumpInfoRow(rh.gs(CoreUiR.string.serial_number), plugin.serialNumber()))
            if (!active) return@buildList
            add(
                PumpInfoRow(
                    rh.gs(R.string.ypsopump_key),
                    when {
                        problem == YpsoProblem.KEY_REJECTED -> rh.gs(R.string.ypsopump_key_rejected_here)
                        driver.hasKey                       -> driver.keyCreatedAt?.let { rh.gs(R.string.ypsopump_key_ok_dated, dateUtil.dateAndTimeString(it), dateUtil.dateAndTimeString(YpsoKeyAge.endsAt(it))) }
                            ?: rh.gs(R.string.ypsopump_key_ok)
                        else                                -> rh.gs(R.string.ypsopump_key_missing)
                    },
                    if (driver.hasKey) StatusLevel.NORMAL else StatusLevel.CRITICAL
                )
            )
            if (problem == YpsoProblem.BOND_LOST) add(PumpInfoRow(rh.gs(R.string.ypsopump_bond), rh.gs(R.string.ypsopump_bond_lost_here), StatusLevel.CRITICAL))
            driver.firmware.value?.let { add(PumpInfoRow(rh.gs(CoreUiR.string.firmware), rh.gs(R.string.ypsopump_firmware_version, it.major, it.minor, it.patch))) }
            clockRow()?.let(::add)
            if (reading != null && status != null) {
                add(PumpInfoRow(rh.gs(CoreUiR.string.last_connection_label), dateUtil.timeString(reading.at)))
                add(
                    PumpInfoRow(
                        rh.gs(R.string.ypsopump_mode),
                        rh.gs(if (status.mode == PumpMode.RUNNING) R.string.ypsopump_running else R.string.ypsopump_stopped),
                        if (reading.delivering) StatusLevel.NORMAL else StatusLevel.WARNING
                    )
                )
                add(
                    PumpInfoRow(
                        rh.gs(CoreUiR.string.reservoir_label),
                        when (val level = status.reservoir) {
                            is Reservoir.Level -> rh.gs(InterfacesR.string.format_insulin_units, level.centiUnits / 100.0)
                            Reservoir.Unknown  -> rh.gs(R.string.ypsopump_level_unknown)
                        },
                        if (status.reservoir is Reservoir.Unknown) StatusLevel.WARNING else StatusLevel.NORMAL
                    )
                )
                add(PumpInfoRow(rh.gs(CoreUiR.string.battery_label), rh.gs(R.string.ypsopump_battery_bars, status.batteryBars)))
            }
            val bolusTime = plugin.lastBolusTime.value
            val bolusAmount = plugin.lastBolusAmount.value
            if (bolusTime != null && bolusAmount != null)
                ch.insulinAmountAgoString(bolusAmount, bolusTime)?.let { add(PumpInfoRow(rh.gs(CoreUiR.string.last_bolus_label), it)) }
            driver.basal.pumpHour()?.let(driver.basal::lastRate)
                ?.let { add(PumpInfoRow(rh.gs(CoreUiR.string.base_basal_rate_label), ch.basalRateString(PumpRate(it / 100.0), true))) }
            if (status != null && status.tempBasalMinutesRemaining > 0)
                add(PumpInfoRow(rh.gs(CoreUiR.string.tempbasal_label), rh.gs(R.string.ypsopump_temp_basal, status.tempBasalPercent.toInt(), status.tempBasalMinutesRemaining.toInt())))
            extendedBolus?.let {
                val text = ch.basalTbrString(ch.toPumpRate(it.rate), it.timestamp, T.msecs(it.duration).mins().toInt(), isExtended = true)
                add(PumpInfoRow(rh.gs(CoreUiR.string.extended_bolus_label), text))
            }
        }
        val primary = if (!active || removing) emptyList() else listOf(
            ScreenAction(rh.gs(CoreUiR.string.refresh), Icons.Filled.Refresh, visible = plugin.isConfigured()) {
                if (plugin.isEnabled()) viewModelScope.launch { commandQueue.readStatus(rh.gs(CoreUiR.string.clicked_connect_to_pump)) }
            },
            ScreenAction(rh.gs(R.string.ypsopump_read_basal_program), Icons.Filled.Schedule, visible = paired && driver.hasKey) {
                if (plugin.isEnabled()) plugin.readScheduleNow()
            },
            ScreenAction(rh.gs(CoreUiR.string.pump_history), Icons.Filled.History, visible = paired) { _events.tryEmit(YpsoOverviewEvent.HISTORY) }
        )
        val management = when {
            removing -> emptyList()
            !paired  -> if (active) listOf(ScreenAction(rh.gs(CoreUiR.string.pump_pair), Icons.Filled.Bluetooth) { _events.tryEmit(YpsoOverviewEvent.PAIR) }) else emptyList()
            else     -> buildList {
                if (active) {
                    add(ScreenAction(rh.gs(R.string.ypsopump_import_key), Icons.Filled.Key) { _events.tryEmit(YpsoOverviewEvent.IMPORT_KEY) })
                    if (driver.hasKey) {
                        add(ScreenAction(rh.gs(R.string.ypsopump_set_time), Icons.Filled.AccessTime) { _events.tryEmit(YpsoOverviewEvent.CONFIRM_SET_TIME) })
                        add(ScreenAction(rh.gs(R.string.ypsopump_set_date), Icons.Filled.DateRange) { _events.tryEmit(YpsoOverviewEvent.CONFIRM_SET_DATE) })
                    }
                    if (problem == YpsoProblem.BOND_LOST)
                        add(ScreenAction(rh.gs(R.string.ypsopump_bond_again), Icons.Filled.Bluetooth) { _events.tryEmit(YpsoOverviewEvent.BOND_AGAIN) })
                }
                add(ScreenAction(rh.gs(CoreUiR.string.pump_unpair), Icons.Filled.Bluetooth) { _events.tryEmit(YpsoOverviewEvent.CONFIRM_UNPAIR) })
            }
        }
        val banner = when {
            removing -> StatusBanner(rh.gs(R.string.ypsopump_unpairing), StatusLevel.WARNING)
            !active  -> StatusBanner(rh.gs(if (paired) R.string.ypsopump_not_selected_paired else R.string.ypsopump_not_selected), StatusLevel.WARNING)
            !paired  -> StatusBanner(rh.gs(R.string.ypsopump_no_pump))
            else     -> communicationStatus.statusBanner()
        }
        return PumpOverviewUiState(
            statusBanner = banner,
            queueStatus = communicationStatus.queueStatus(),
            infoRows = rows,
            primaryActions = primary,
            managementActions = management
        )
    }

    private companion object {

        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy HH:mm")
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy")
    }
}
