package app.aaps.pump.ypsopump.protocol

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Bytes a real pump sent (acceptance T1). Encrypted captures were re-encrypted by legacy's author under
 * [PUBLIC_TEST_KEY]; the decrypted bodies are the pump's own (legacy issue 6, 2026-09-08).
 */
class YpsoCapturedPacketsTest {

    // Legacy test CapturedStatusProtocolTest.kt:17-20; pump in Stop, 2026-09-08, V05.00.52 (facts S1, S7).
    private val stoppedStatus = arrayOf(
        "142fd1c1c017eb4678c3d76ff187e084cb6782c8", "24458af9006a106c3385e60aed47898cab13c3df",
        "34a3656123c7a7a3de8d5c250269614216d7bc9e", "44d72b3f175dd6024a2c2d528e1ddf48"
    )

    @Test
    fun `stopped system status decrypts and decodes`() {
        val body = openCapture(*stoppedStatus)
        assertThat(body.toHex()).isEqualTo("030310000002000000006400000000000000a4ec")
        assertThat(YpsoStatus.decodeSystemStatus(body).ok()).isEqualTo(
            SystemStatus(PumpMode.STOPPED, Reservoir.Level(4099), 2, 0, 100, 0)
        )
    }

    @Test
    fun `zero percent temporary basal status decrypts and decodes`() {
        // Legacy test CapturedStatusProtocolTest.kt:90-93; 2026-09-08, V05.00.52 (fact S9).
        val body = openCapture(
            "149adcf8618cf76666f2160bd666a4f0dfb25a12", "24939517e74e6d7c9ed81c790bc55dde5d814c8c",
            "34eda1ce966b68b3b1eb799d709d6092b5e4283b", "4471ce266e4cef4355192710545e1e0f"
        )
        assertThat(body.toHex()).isEqualTo("0a7e0d00000300000000000000003b000000d660")
        assertThat(YpsoStatus.decodeSystemStatus(body).ok()).isEqualTo(
            SystemStatus(PumpMode.RUNNING, Reservoir.Level(3454), 3, 0, 0, 59)
        )
    }

    @Test
    fun `a status with an unknown level decodes to its own reservoir value`() {
        // Legacy test CapturedStatusProtocolTest.kt:112-115; 2026-09-09, V05.00.52 (fact S5, legacy issue 8).
        val body = openCapture(
            "14ae0e2a6d65cd3086114ea1c7a2066a4f2966e2", "24f3b5083fccc274dbe3ecbabab8377c18a80e30",
            "34b580d534c651e54d77b5a6a39e05133592e638", "446680c8ff84ceaf5963821ad5b11529"
        )
        assertThat(body.toHex()).isEqualTo("03ffffffff0300000000640000000000000076be")
        val status = YpsoStatus.decodeSystemStatus(body).ok()
        assertThat(status.reservoir).isEqualTo(Reservoir.Unknown)
        assertThat(status.mode).isEqualTo(PumpMode.STOPPED)
    }

    @Test
    fun `status payloads read in plain decode with their checksum`() {
        // Legacy test StatusCommandTest.kt:12-14 and :34, bodies without checksum; date not recorded, V05.00.52
        // (facts S6, S8, S9). The checksum was appended outside this code, by a Python implementation of fact C1.
        assertThat(YpsoStatus.decodeSystemStatus(hex("0a09100000024e00000082000000900000007a96")).ok())
            .isEqualTo(SystemStatus(PumpMode.RUNNING, Reservoir.Level(4105), 2, 78, 130, 144))
        assertThat(YpsoStatus.decodeSystemStatus(hex("0a06100000023c00000064000000000000004fa9")).ok())
            .isEqualTo(SystemStatus(PumpMode.RUNNING, Reservoir.Level(4102), 2, 60, 100, 0))
        assertThat(YpsoStatus.decodeSystemStatus(hex("0ae9420000033200000064000000000000008351")).ok())
            .isEqualTo(SystemStatus(PumpMode.RUNNING, Reservoir.Level(17129), 3, 50, 100, 0))
    }

    @Test
    fun `square bolus status decrypts and decodes`() {
        // Legacy test CapturedStatusProtocolTest.kt:39-43; 0.50 U over 15 min, date not recorded, V05.00.52 (fact S16).
        val status = YpsoStatus.decodeBolusStatus(
            openCapture(
                "162aef7aef8d1ee70091e30be64c4f54bdd07e93", "264467606e7b25b4f2c018a24be1b1ee4d66ffbd",
                "36a7ab1f0ffd7a704de7d790eaa6bdaf6353907d", "46b91d8c53981741309c7e55eb5f1bbed1c76391",
                "56cba6317e5d2f0399f885f866fc790db5fb6760", "666a"
            )
        ).ok()
        assertThat(status.fast.state).isEqualTo(BolusState.IDLE)
        assertThat(status.slow.state).isEqualTo(BolusState.DELIVERING)
        assertThat(status.slow.totalCentiUnits).isEqualTo(50)
        assertThat(status.slow.injectedCentiUnits).isEqualTo(17)
        assertThat(status.slow.minutesElapsed).isEqualTo(5)
        assertThat(status.slow.minutesProgrammed).isEqualTo(15)
        assertThat(status.slow.sequence).isEqualTo(47494)
    }

    @Test
    fun `combination bolus status decrypts and decodes`() {
        // Legacy test CapturedStatusProtocolTest.kt:56-60; 1.0 U, 0.5 U now, date not recorded, V05.00.52 (facts S12, S14).
        val body = openCapture(
            "16bcfc495d3553eb628a1bf28fab9ebd80582220", "264c51a9302bbb034bbf78caa52fbea698e0908a",
            "36d1948c6bb9c4a668439d4dc14678d17ef085cf", "462c295c87cdbc0412ae1f011d3735795e0aba87",
            "565d7b6041cb592742dce82efd28b54c86947f8f", "661a"
        )
        assertThat(body.toHex()).isEqualTo("000000000000000000000000000387b9000032000000640000003200000032000000010000000f00000060c8")
        assertThat(YpsoStatus.decodeBolusStatus(body).ok()).isEqualTo(
            BolusStatus(
                FastBolus(BolusState.IDLE, 0, 0, 0),
                SlowBolus(BolusState.DELIVERING_COMBINATION, 47495, 50, 100, 50, 50, 1, 15)
            )
        )
    }

    @Test
    fun `standard bolus status decrypts and decodes`() {
        // Legacy test CapturedStatusProtocolTest.kt:75-79; 1.00 U, date not recorded, V05.00.52 (facts S11, S14).
        val status = YpsoStatus.decodeBolusStatus(
            openCapture(
                "16f3acace3ecf191ddee5ed9ee45ace6623ac820", "26fe19fa093ece03b74a64aa1ab77460f5639f0c",
                "364628a046607b3a256d74b530607667fcd2d6bc", "46da93dc66b343f802f00115694846b6540c0193",
                "564e142a7b7ecaa5401f305d46cd1070e1141569", "6655"
            )
        ).ok()
        assertThat(status.fast.state).isEqualTo(BolusState.DELIVERING)
        assertThat(status.fast.totalCentiUnits).isEqualTo(100)
        assertThat(status.fast.injectedCentiUnits).isEqualTo(79)
        assertThat(status.fast.sequence).isEqualTo(47496)
        assertThat(status.slow.state).isEqualTo(BolusState.IDLE)
    }

    @Test
    fun `six frame read reassembles`() {
        // Legacy test YpsoFramingTest.kt:15-23; origin of the encryption key unknown, date not recorded (fact F2).
        val frames = listOf(
            "16cc44aa9908e5f3ed057e1b95d0694b762524eb", "266df12e6d701a24ba89a15e059a5b46575754f4",
            "3604bc131b7400f802478307eaa6c57b099a9f80", "469afb5b245a76d1c1f00f4c007a1ce870bc6b5b",
            "56a3ee812c2a1888b9a437f724905769e374e0f1", "66fc"
        ).map(::hex)
        assertThat(YpsoFraming.reassemble(frames).ok().toHex()).isEqualTo(
            "cc44aa9908e5f3ed057e1b95d0694b762524eb6df12e6d701a24ba89a15e059a5b4" +
                "6575754f404bc131b7400f802478307eaa6c57b099a9f809afb5b245a76d1c1f00f4" +
                "c007a1ce870bc6b5ba3ee812c2a1888b9a437f724905769e374e0f1fc"
        )
    }

    @Test
    fun `extended bolus start and cancel notifications decode`() {
        // Legacy test YpsoBolusNotificationTest.kt:18-20; started 13:46:29, cancel announced 13:51:29, date not recorded, V05.00.52 (facts N3, N5).
        assertThat(YpsoStatus.decodeBolusNotification(hex("000000000001ecbb00005d45f1")).ok())
            .isEqualTo(BolusNotification(NotifiedState.IDLE, 0, NotifiedState.STARTED, 48108))
        assertThat(YpsoStatus.decodeBolusNotification(hex("000000000004ecbb00005e543c")).ok())
            .isEqualTo(BolusNotification(NotifiedState.IDLE, 0, NotifiedState.ENDED, 48108))
    }

    @Test
    fun `immediate bolus start and end notifications decode`() {
        // Legacy test YpsoBolusNotificationTest.kt:33-34; date not recorded, V05.00.52 (facts N2, N3).
        assertThat(YpsoStatus.decodeBolusNotification(hex("01edbb000000000000005f4fb3")).ok())
            .isEqualTo(BolusNotification(NotifiedState.STARTED, 48109, NotifiedState.IDLE, 0))
        assertThat(YpsoStatus.decodeBolusNotification(hex("04edbb000000000000006055ed")).ok())
            .isEqualTo(BolusNotification(NotifiedState.ENDED, 48109, NotifiedState.IDLE, 0))
    }

    @Test
    fun `clock change history rows decode and classify`() {
        // Legacy test YpsoPumpLocalTimeTest.kt:21-24, rows read with a probe build (legacy pull request 315);
        // set-back 2026-10-25, the others 2026-10-27 and 2026-10-28; firmware not stated (fact H24).
        val setBack = YpsoHistory.decodeRow(hex("4b3970320d020033000000b5d8000003022fe8")).ok()
        assertThat(setBack).isEqualTo(HistoryRow(846215499, 13, 2, 51, 0, 55477, 515))
        assertThat(setBack.pumpWallClock).isEqualTo(LocalDateTime.of(2026, 10, 25, 3, 51, 39))
        assertThat(YpsoHistory.classify(setBack).ok()).isEqualTo(HistoryEvent.TimeSet(LocalTime.of(2, 51, 0)))

        val dateForward = YpsoHistory.decodeRow(hex("69b673320c1c000a001a00ccda00000400c6e6")).ok()
        assertThat(dateForward.sequence).isEqualTo(56012)
        assertThat(YpsoHistory.classify(dateForward).ok()).isEqualTo(HistoryEvent.DateSet(LocalDate.of(2026, 10, 28)))

        val time = YpsoHistory.decodeRow(hex("120875320d130017000000cdda00000300bbc3")).ok()
        assertThat(YpsoHistory.classify(time).ok()).isEqualTo(HistoryEvent.TimeSet(LocalTime.of(19, 23, 0)))

        val dateBack = YpsoHistory.decodeRow(hex("1c0875320c1b000a001a00cfda000001004826")).ok()
        assertThat(dateBack.ringIndex).isEqualTo(1)
        assertThat(YpsoHistory.classify(dateBack).ok()).isEqualTo(HistoryEvent.DateSet(LocalDate.of(2026, 10, 27)))
    }

    @Test
    fun `history timestamp is the pump wall clock`() {
        // Fact H11: 842796136 s read 2026-09-15 14:02:16 on the pump's screen, V05.00.52.
        assertThat(HistoryRow(842796136, 2, 0, 0, 0, 0, 0).pumpWallClock).isEqualTo(LocalDateTime.of(2026, 9, 15, 14, 2, 16))
    }

    @Test
    fun `pump date and time decode`() {
        // Fact K1: bytes from legacy test YpsoProfileReadbackTest.kt:128-129; 2026-09-16, V05.00.52.
        assertThat(YpsoClock.decodeDate(hex("ea070910")).ok()).isEqualTo(LocalDate.of(2026, 9, 16))
        assertThat(YpsoClock.decodeTime(hex("17351c")).ok()).isEqualTo(LocalTime.of(23, 53, 28))
    }

    @Test
    fun `version strings decode`() {
        // Facts G2 to G4, text recorded in legacy issue 6 (2026-09-08) and legacy issue 13 (2026-09-15), V05.00.52.
        assertThat(YpsoVersions.decodeFirmware("V05.00.52\u0000".toByteArray()).ok()).isEqualTo(FirmwareVersion(5, 0, 52))
        assertThat(YpsoVersions.decodeServiceVersion("1.3\u0000".toByteArray()).ok()).isEqualTo(ServiceVersion(1, 3))
        assertThat(YpsoVersions.decodeServiceVersion("1.4".toByteArray()).ok()).isEqualTo(ServiceVersion(1, 4))
    }
}
