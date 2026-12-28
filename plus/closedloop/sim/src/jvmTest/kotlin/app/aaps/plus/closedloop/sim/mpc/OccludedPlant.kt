package app.aaps.plus.closedloop.sim.mpc

import app.aaps.plus.closedloop.sim.plant.Plant
import app.aaps.plus.closedloop.sim.plant.PlantDelivery
import app.aaps.plus.closedloop.sim.plant.PlantEvent
import app.aaps.plus.closedloop.sim.plant.PlantState

data class OcclusionWindow(
    val startMs: Long,
    val endMs: Long,
    val deliveryFraction: Double
)

class OccludedPlant(
    private val delegate: Plant,
    private val windows: List<OcclusionWindow>
) : Plant {

    override val id: String = "${delegate.id}-occluded"

    var totalCommandedInsulinUnits: Double = 0.0
        private set

    var totalPhysicalInsulinUnits: Double = 0.0
        private set

    override fun state(): PlantState = delegate.state()

    override fun stepOneMinute(
        timeMs: Long,
        delivery: PlantDelivery,
        events: List<PlantEvent>
    ): PlantState {
        val fraction = windows.firstOrNull { timeMs >= it.startMs && timeMs < it.endMs }
            ?.let { window ->
                if (window.deliveryFraction.isFinite()) {
                    window.deliveryFraction.coerceIn(0.0, 1.0)
                } else {
                    0.0
                }
            }
            ?: 1.0
        val physicalDelivery = PlantDelivery(
            basalRateUph = delivery.basalRateUph * fraction,
            bolusUnits = delivery.bolusUnits * fraction
        )
        totalCommandedInsulinUnits += delivery.basalRateUph / 60.0 + delivery.bolusUnits
        totalPhysicalInsulinUnits += physicalDelivery.basalRateUph / 60.0 + physicalDelivery.bolusUnits
        return delegate.stepOneMinute(timeMs, physicalDelivery, events)
    }
}
