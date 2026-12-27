package app.aaps.plus.closedloop.sim.plant.simglucose

import app.aaps.plus.closedloop.sim.plant.Plant
import app.aaps.plus.closedloop.sim.plant.PlantDelivery
import app.aaps.plus.closedloop.sim.plant.PlantEvent
import app.aaps.plus.closedloop.sim.plant.PlantState
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

@Serializable
data class SimglucoseMetadata(
    val patient: String,
    val bwKg: Double,
    val basalUph: Double,
    val cr: Double? = null,
    val cf: Double? = null,
    val tdi: Double? = null,
    val plasmaGlucoseMgdl: Double,
    val interstitialGlucoseMgdl: Double,
    val activeCarbGrams: Double = 0.0
)

@Serializable
internal data class SimglucoseReadyMessage(
    val type: String,
    val patient: String,
    val bwKg: Double,
    val basalUph: Double,
    val cr: Double? = null,
    val cf: Double? = null,
    val tdi: Double? = null,
    val plasmaGlucoseMgdl: Double,
    val interstitialGlucoseMgdl: Double,
    val activeCarbGrams: Double = 0.0
)

@Serializable
internal data class SimglucoseStepRequest(
    val type: String = "step",
    val timeMs: Long,
    val basalRateUph: Double,
    val bolusUnits: Double,
    val mealGrams: Double
)

@Serializable
internal data class SimglucoseCloseRequest(
    val type: String = "close"
)

@Serializable
internal data class SimglucoseStateResponse(
    val type: String,
    val timeMs: Long,
    val plasmaGlucoseMgdl: Double,
    val interstitialGlucoseMgdl: Double,
    val activeCarbGrams: Double = 0.0
)

/**
 * Out-of-process `simglucose` [Plant] bridge using newline-delimited JSON over stdio.
 *
 * Keeps `simglucose` and its UVA/Padova S2008 parameter CSV completely external to the repository
 * (MIT code vs unresolved S2008 cohort provenance; Python <= 3.11 + `setuptools<81` + pinned
 * `simglucose==0.2.11`). Passes harness-quantised delivery directly in U/min to `T1DPatient`,
 * bypassing `simglucose`'s pmol/min pump actuator quantisation bug.
 */
class SimglucoseStdioPlant private constructor(
    startTimeMs: Long,
    private val reader: BufferedReader,
    private val writer: BufferedWriter,
    private val process: Process?,
    private val startupTimeoutMs: Long = DEFAULT_STARTUP_TIMEOUT_MS,
    private val stepTimeoutMs: Long = DEFAULT_STEP_TIMEOUT_MS
) : Plant, AutoCloseable {

    override val id: String
    val metadata: SimglucoseMetadata

    private var currentState: PlantState
    private var closed: Boolean = false
    private val stderrBuffer = BoundedStderrBuffer(MAX_STDERR_CHARS)
    private val readExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "simglucose-stdio-reader").apply { isDaemon = true }
    }

    init {
        process?.errorStream?.let { errStream ->
            startStderrDrainer(errStream, stderrBuffer)
        }
        val readyLine = readLineBounded(startupTimeoutMs, "ready handshake")
        val ready = PROTOCOL_JSON.decodeFromString(SimglucoseReadyMessage.serializer(), readyLine)
        require(ready.type == "ready") {
            "Expected ready handshake, got type=${ready.type}${stderrSuffix()}"
        }
        require(ready.plasmaGlucoseMgdl.isFinite() && ready.interstitialGlucoseMgdl.isFinite()) {
            "Non-finite initial glucose from simglucose bridge: $ready${stderrSuffix()}"
        }
        metadata = SimglucoseMetadata(
            patient = ready.patient,
            bwKg = ready.bwKg,
            basalUph = ready.basalUph,
            cr = ready.cr,
            cf = ready.cf,
            tdi = ready.tdi,
            plasmaGlucoseMgdl = ready.plasmaGlucoseMgdl,
            interstitialGlucoseMgdl = ready.interstitialGlucoseMgdl,
            activeCarbGrams = ready.activeCarbGrams
        )
        id = "$ID_PREFIX:${ready.patient}"
        currentState = PlantState(
            timeMs = startTimeMs,
            plasmaGlucoseMgdl = ready.plasmaGlucoseMgdl,
            interstitialGlucoseMgdl = ready.interstitialGlucoseMgdl,
            sensitivityFactor = 1.0,
            activeCarbGrams = ready.activeCarbGrams
        )
    }

    override fun state(): PlantState = currentState

    override fun stepOneMinute(
        timeMs: Long,
        delivery: PlantDelivery,
        events: List<PlantEvent>
    ): PlantState {
        check(!closed) { "SimglucoseStdioPlant is already closed" }
        require(delivery.basalRateUph.isFinite() && delivery.basalRateUph >= 0.0) {
            "basalRateUph must be finite and >= 0: ${delivery.basalRateUph}"
        }
        require(delivery.bolusUnits.isFinite() && delivery.bolusUnits >= 0.0) {
            "bolusUnits must be finite and >= 0: ${delivery.bolusUnits}"
        }
        var mealGrams = 0.0
        for (ev in events) {
            when (ev) {
                is PlantEvent.Meal -> {
                    require(ev.grams.isFinite() && ev.grams >= 0.0) { "Invalid meal grams: ${ev.grams}" }
                    mealGrams += ev.grams
                }
                is PlantEvent.SensitivityShift -> {
                    throw UnsupportedOperationException(
                        "SimglucoseStdioPlant ($id) does not support PlantEvent.SensitivityShift " +
                            "(simglucose T1DPatient has fixed parameters)"
                    )
                }
            }
        }

        val req = SimglucoseStepRequest(
            timeMs = timeMs,
            basalRateUph = delivery.basalRateUph,
            bolusUnits = delivery.bolusUnits,
            mealGrams = mealGrams
        )
        writer.write(PROTOCOL_JSON.encodeToString(SimglucoseStepRequest.serializer(), req))
        writer.newLine()
        writer.flush()

        val respLine = readLineBounded(stepTimeoutMs, "step at timeMs=$timeMs")
        val resp = PROTOCOL_JSON.decodeFromString(SimglucoseStateResponse.serializer(), respLine)
        require(resp.type == "state") {
            "Expected state response, got type=${resp.type}${stderrSuffix()}"
        }
        check(resp.plasmaGlucoseMgdl.isFinite() && resp.interstitialGlucoseMgdl.isFinite()) {
            "Non-finite glucose returned by simglucose bridge at timeMs=$timeMs: $resp${stderrSuffix()}"
        }

        currentState = PlantState(
            timeMs = timeMs,
            plasmaGlucoseMgdl = resp.plasmaGlucoseMgdl,
            interstitialGlucoseMgdl = resp.interstitialGlucoseMgdl,
            sensitivityFactor = 1.0,
            activeCarbGrams = resp.activeCarbGrams
        )
        return currentState
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching {
            writer.write(PROTOCOL_JSON.encodeToString(SimglucoseCloseRequest.serializer(), SimglucoseCloseRequest()))
            writer.newLine()
            writer.flush()
        }
        runCatching { writer.close() }
        runCatching { reader.close() }
        readExecutor.shutdownNow()
        process?.let { proc ->
            runCatching {
                if (!proc.waitFor(3, TimeUnit.SECONDS)) {
                    proc.destroyForcibly()
                }
            }
        }
    }

    private fun readLineBounded(timeoutMs: Long, phase: String): String {
        val future = readExecutor.submit(Callable { reader.readLine() })
        return try {
            val line = future.get(timeoutMs, TimeUnit.MILLISECONDS)
            line ?: throw IllegalStateException(
                "simglucose bridge closed stdout unexpectedly during $phase${stderrSuffix()}"
            )
        } catch (e: TimeoutException) {
            future.cancel(true)
            process?.destroyForcibly()
            close()
            throw IllegalStateException(
                "Timed out after ${timeoutMs}ms waiting for simglucose bridge during $phase${stderrSuffix()}",
                e
            )
        } catch (e: Exception) {
            if (e is IllegalStateException) throw e
            process?.destroyForcibly()
            throw IllegalStateException(
                "Error reading from simglucose bridge during $phase${stderrSuffix()}",
                e
            )
        }
    }

    private fun stderrSuffix(): String {
        val captured = stderrBuffer.snapshot().trim()
        return if (captured.isEmpty()) "" else " | stderr: $captured"
    }

    private class BoundedStderrBuffer(private val maxChars: Int) {

        private val buf = StringBuilder()

        @Synchronized
        fun append(chunk: String) {
            buf.append(chunk)
            if (buf.length > maxChars) {
                buf.delete(0, buf.length - maxChars)
            }
        }

        @Synchronized
        fun snapshot(): String = buf.toString()
    }

    companion object {

        const val ID_PREFIX: String = "simglucose-stdio"
        const val SIMGLUCOSE_PINNED_SPEC: String = "simglucose==0.2.11"
        const val DEFAULT_STARTUP_TIMEOUT_MS: Long = 60_000L
        const val DEFAULT_STEP_TIMEOUT_MS: Long = 10_000L
        private const val MAX_STDERR_CHARS: Int = 8_192

        internal val PROTOCOL_JSON: Json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        private fun startStderrDrainer(stream: InputStream, target: BoundedStderrBuffer) {
            Thread(
                {
                    runCatching {
                        InputStreamReader(stream, StandardCharsets.UTF_8).use { r ->
                            val charBuf = CharArray(1024)
                            while (true) {
                                val n = r.read(charBuf)
                                if (n < 0) break
                                target.append(String(charBuf, 0, n))
                            }
                        }
                    }
                },
                "simglucose-stderr-drainer"
            ).apply {
                isDaemon = true
                start()
            }
        }

        /**
         * Launches `simglucose_stdio_plant.py` out-of-process via
         * `uv run --python 3.11 --with "setuptools<81" --with "simglucose==0.2.11"`.
         */
        fun launchWithUv(
            patientName: String,
            startTimeMs: Long,
            scriptFile: File,
            seed: Int = 1,
            uvExecutable: String = System.getProperty("aaps.sim.uvBin") ?: "uv",
            startupTimeoutMs: Long = DEFAULT_STARTUP_TIMEOUT_MS,
            stepTimeoutMs: Long = DEFAULT_STEP_TIMEOUT_MS
        ): SimglucoseStdioPlant {
            require(scriptFile.isFile) { "simglucose bridge script not found: ${scriptFile.absolutePath}" }
            val cmd = listOf(
                uvExecutable,
                "run",
                "--python",
                "3.11",
                "--with",
                "setuptools<81",
                "--with",
                SIMGLUCOSE_PINNED_SPEC,
                "python",
                scriptFile.absolutePath,
                "--patient",
                patientName,
                "--seed",
                seed.toString()
            )
            val pb = ProcessBuilder(cmd)
            pb.redirectErrorStream(false)
            val process = pb.start()
            val reader = BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(process.outputStream, StandardCharsets.UTF_8))
            return try {
                SimglucoseStdioPlant(startTimeMs, reader, writer, process, startupTimeoutMs, stepTimeoutMs)
            } catch (e: Exception) {
                process.destroyForcibly()
                throw e
            }
        }

        /**
         * Test seam for exercising the NDJSON protocol over in-memory streams without Python.
         */
        internal fun fromStreams(
            startTimeMs: Long,
            reader: BufferedReader,
            writer: BufferedWriter,
            startupTimeoutMs: Long = DEFAULT_STARTUP_TIMEOUT_MS,
            stepTimeoutMs: Long = DEFAULT_STEP_TIMEOUT_MS
        ): SimglucoseStdioPlant =
            SimglucoseStdioPlant(startTimeMs, reader, writer, process = null, startupTimeoutMs, stepTimeoutMs)
    }
}
