package app.aaps.plus.closedloop.sim.plant.simglucose

import app.aaps.plus.closedloop.sim.plant.PlantDelivery
import app.aaps.plus.closedloop.sim.plant.PlantEvent
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.StringReader
import java.io.StringWriter

class SimglucoseProtocolTest {

    @Test
    fun ndjsonHandshakeStepAndCloseRoundTripWithoutPython() {
        val incoming = """
            {"type":"ready","patient":"adult#001","bwKg":102.32,"basalUph":1.267,"cr":12.0,"cf":30.0,"tdi":50.0,"plasmaGlucoseMgdl":138.56,"interstitialGlucoseMgdl":138.56,"activeCarbGrams":0.0}
            {"type":"state","timeMs":60000,"plasmaGlucoseMgdl":142.1,"interstitialGlucoseMgdl":139.2,"activeCarbGrams":45.0}
        """.trimIndent() + "\n"

        val outBuffer = StringWriter()
        val plant = SimglucoseStdioPlant.fromStreams(
            startTimeMs = 0L,
            reader = BufferedReader(StringReader(incoming)),
            writer = BufferedWriter(outBuffer)
        )

        plant.use { p ->
            assertThat(p.id).isEqualTo("simglucose-stdio:adult#001")
            assertThat(p.metadata.bwKg).isWithin(1e-6).of(102.32)
            assertThat(p.metadata.basalUph).isWithin(1e-6).of(1.267)
            assertThat(p.state().plasmaGlucoseMgdl).isWithin(1e-6).of(138.56)
            assertThat(p.state().interstitialGlucoseMgdl).isWithin(1e-6).of(138.56)

            val next = p.stepOneMinute(
                timeMs = 60_000L,
                delivery = PlantDelivery(basalRateUph = 1.25, bolusUnits = 3.5),
                events = listOf(PlantEvent.Meal(grams = 50.0, announced = true))
            )
            assertThat(next.plasmaGlucoseMgdl).isWithin(1e-6).of(142.1)
            assertThat(next.interstitialGlucoseMgdl).isWithin(1e-6).of(139.2)
            assertThat(next.activeCarbGrams).isWithin(1e-6).of(45.0)
        }

        val sentLines = outBuffer.toString().trim().lines()
        assertThat(sentLines).hasSize(2)
        val stepReq = SimglucoseStdioPlant.PROTOCOL_JSON.decodeFromString(SimglucoseStepRequest.serializer(), sentLines[0])
        assertThat(stepReq.type).isEqualTo("step")
        assertThat(stepReq.basalRateUph).isWithin(1e-9).of(1.25)
        assertThat(stepReq.bolusUnits).isWithin(1e-9).of(3.5)
        assertThat(stepReq.mealGrams).isWithin(1e-9).of(50.0)
        val closeReq = SimglucoseStdioPlant.PROTOCOL_JSON.decodeFromString(SimglucoseCloseRequest.serializer(), sentLines[1])
        assertThat(closeReq.type).isEqualTo("close")
    }

    @Test
    fun sensitivityShiftThrowsUnsupportedOperationException() {
        val readyOnly = """
            {"type":"ready","patient":"adult#001","bwKg":102.32,"basalUph":1.267,"cr":10.0,"cf":8.8,"tdi":50.4,"plasmaGlucoseMgdl":138.56,"interstitialGlucoseMgdl":138.56,"activeCarbGrams":0.0}
        """.trimIndent() + "\n"
        val outBuffer = StringWriter()
        SimglucoseStdioPlant.fromStreams(
            startTimeMs = 0L,
            reader = BufferedReader(StringReader(readyOnly)),
            writer = BufferedWriter(outBuffer)
        ).use { plant ->
            var threw = false
            try {
                plant.stepOneMinute(
                    timeMs = 60_000L,
                    delivery = PlantDelivery(1.25),
                    events = listOf(PlantEvent.SensitivityShift(factor = 1.3, durationMinutes = 60))
                )
            } catch (_: UnsupportedOperationException) {
                threw = true
            }
            assertThat(threw).isTrue()
        }
    }

    @Test
    fun stalledBridgeTriggersBoundedReadTimeout() {
        val readyLine = """
            {"type":"ready","patient":"adult#001","bwKg":102.32,"basalUph":1.267,"cr":10.0,"cf":8.8,"tdi":50.4,"plasmaGlucoseMgdl":138.56,"interstitialGlucoseMgdl":138.56,"activeCarbGrams":0.0}
        """.trimIndent() + "\n"
        val blockingReader = object : BufferedReader(StringReader(readyLine)) {
            private var returnedReady = false
            override fun readLine(): String? {
                if (!returnedReady) {
                    returnedReady = true
                    return super.readLine()
                }
                Thread.sleep(5_000L)
                return null
            }
        }
        val outBuffer = StringWriter()
        SimglucoseStdioPlant.fromStreams(
            startTimeMs = 0L,
            reader = blockingReader,
            writer = BufferedWriter(outBuffer),
            stepTimeoutMs = 150L
        ).use { plant ->
            var message = ""
            try {
                plant.stepOneMinute(60_000L, PlantDelivery(1.25))
            } catch (e: IllegalStateException) {
                message = e.message.orEmpty()
            }
            assertThat(message).contains("Timed out")
        }
    }
}
