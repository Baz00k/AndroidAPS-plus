package app.aaps.plus.closedloop.sim.plant

data class PlantDelivery(
    val basalRateUph: Double,
    val bolusUnits: Double = 0.0
)

sealed interface PlantEvent {

    data class Meal(
        val grams: Double,
        val announced: Boolean
    ) : PlantEvent

    data class SensitivityShift(
        val factor: Double,
        val durationMinutes: Int
    ) : PlantEvent
}

data class PlantState(
    val timeMs: Long,
    val plasmaGlucoseMgdl: Double,
    val sensitivityFactor: Double = 1.0,
    val activeCarbGrams: Double = 0.0,
    val interstitialGlucoseMgdl: Double = plasmaGlucoseMgdl
)

interface Plant {

    val id: String

    fun state(): PlantState

    fun stepOneMinute(
        timeMs: Long,
        delivery: PlantDelivery,
        events: List<PlantEvent> = emptyList()
    ): PlantState
}
