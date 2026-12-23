package app.aaps.plus.home

import app.aaps.core.data.model.RM
import app.aaps.plus.home.Availability.Off
import app.aaps.plus.home.Availability.On
import app.aaps.plus.home.Availability.RecordOnly
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test

internal class HomeAvailabilityTest {

    private val ready = ActionConditions(profileActive = true, runningMode = RM.Mode.CLOSED_LOOP, pumpInitialized = true, pumpSuspended = false)

    private fun assertAvailability(
        conditions: ActionConditions,
        insulin: Availability,
        calculator: Availability,
        quickWizard: Availability,
        tempBasal: Availability,
        extendedBolus: Availability,
        fill: Availability
    ) {
        val expected = mapOf(
            HomeAction.INSULIN to insulin,
            HomeAction.CALCULATOR to calculator,
            HomeAction.QUICK_WIZARD_WITH_INSULIN to quickWizard,
            HomeAction.TEMP_BASAL to tempBasal,
            HomeAction.EXTENDED_BOLUS to extendedBolus,
            HomeAction.FILL to fill,
            HomeAction.CARBS to On,
            HomeAction.TEMP_TARGET to On,
            HomeAction.PROFILE to On,
            HomeAction.LOG_ENTRY to On
        )
        for (action in HomeAction.entries) assertWithMessage("$action").that(availabilityOf(action, conditions)).isEqualTo(expected[action])
    }

    @Test
    fun `everything is on while the pump delivers, whatever the loop does`() {
        for (mode in listOf(RM.Mode.CLOSED_LOOP, RM.Mode.CLOSED_LOOP_LGS, RM.Mode.OPEN_LOOP, RM.Mode.DISABLED_LOOP, RM.Mode.SUSPENDED_BY_USER))
            assertAvailability(ready.copy(runningMode = mode), On, On, On, On, On, On)
    }

    @Test
    fun `a disconnected pump leaves only logging and filling`() {
        val off = Off(OffReason.PUMP_DISCONNECTED)
        assertAvailability(ready.copy(runningMode = RM.Mode.DISCONNECTED_PUMP), RecordOnly, RecordOnly, off, off, off, On)
    }

    @Test
    fun `a suspended pump leaves only logging and filling`() {
        val off = Off(OffReason.PUMP_SUSPENDED)
        assertAvailability(ready.copy(runningMode = RM.Mode.SUSPENDED_BY_PUMP, pumpSuspended = true), RecordOnly, RecordOnly, off, off, off, On)
    }

    @Test
    fun `insulin says log only once the running mode makes upstream's screen record only`() {
        val off = Off(OffReason.PUMP_SUSPENDED)
        assertAvailability(ready.copy(pumpSuspended = true), On, On, off, off, off, On)
    }

    @Test
    fun `a pump that is not ready takes nothing`() {
        val off = Off(OffReason.PUMP_NOT_READY)
        assertAvailability(ready.copy(pumpInitialized = false), RecordOnly, RecordOnly, off, off, off, off)
    }

    @Test
    fun `an unknown running mode never offers a delivery`() {
        val off = Off(OffReason.PUMP_NOT_READY)
        assertAvailability(ready.copy(runningMode = null), RecordOnly, RecordOnly, off, off, off, On)
    }

    @Test
    fun `without a profile nothing is calculated`() {
        val off = Off(OffReason.NO_PROFILE)
        assertAvailability(ready.copy(profileActive = false), On, off, off, On, On, On)
    }

    @Test
    fun `without a profile the calculator is off also when it would only log`() {
        val conditions = ready.copy(profileActive = false, runningMode = RM.Mode.DISCONNECTED_PUMP)
        assertWithMessage("calculator").that(availabilityOf(HomeAction.CALCULATOR, conditions)).isEqualTo(Off(OffReason.NO_PROFILE))
    }

    @Test
    fun `a super bolus keeps its zero basal but allows a bolus`() {
        val off = Off(OffReason.SUPER_BOLUS)
        assertAvailability(ready.copy(runningMode = RM.Mode.SUPER_BOLUS), On, On, On, off, off, On)
    }
}
