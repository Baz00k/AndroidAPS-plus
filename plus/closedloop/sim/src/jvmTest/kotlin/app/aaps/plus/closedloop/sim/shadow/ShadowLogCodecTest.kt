package app.aaps.plus.closedloop.sim.shadow

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ShadowLogCodecTest {

    private val minimal = """{"schemaVersion":"aapsplus-shadow-v1","timestampMs":$START,"live":{"algorithm":"SMB","valid":true,"timedOut":false},""" +
        """"shadow":{"algorithm":"HOVORKA_MPC","rateUph":0.5,"durationMinutes":30,"valid":true,"timedOut":false}}"""

    @Test
    fun `every field survives a round trip on one line`() {
        val line = ShadowLogCodec.encode(FULL)
        assertThat(line).doesNotContain("\n")
        assertThat(ShadowLogCodec.decode(line)).isEqualTo(FULL)
        assertThat(ShadowLogCodec.decode(ShadowLogCodec.encode(record(0)))).isEqualTo(record(0))
    }

    @Test
    fun `a line names its schema and says whether each decision was valid`() {
        val line = ShadowLogCodec.encode(record(0))
        assertThat(line).startsWith("""{"schemaVersion":"aapsplus-shadow-v1","timestampMs":$START""")
        assertThat(Regex(""""valid":true""").findAll(line).count()).isEqualTo(2)
        assertThat(Regex(""""timedOut":false""").findAll(line).count()).isEqualTo(2)
    }

    @Test
    fun `optional fields may be absent or null`() {
        assertThat(ShadowLogCodec.decode(minimal).shadow.rateUph).isEqualTo(0.5)
        assertThat(ShadowLogCodec.decode(minimal.replace(""""live":""", """"iobUnits":null,"live":""")).iobUnits).isNull()
    }

    @Test
    fun `no number that is not finite is written`() {
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            listOf(
                FULL.copy(glucoseMgdl = bad), FULL.copy(iobUnits = bad), FULL.copy(cobGrams = bad), FULL.copy(scheduledBasalUph = bad),
                FULL.copy(live = FULL.live.copy(rateUph = bad)), FULL.copy(live = FULL.live.copy(eventualBgMgdl = bad)),
                FULL.copy(shadow = FULL.shadow.copy(bolusUnits = bad)), FULL.copy(shadow = FULL.shadow.copy(targetBgMgdl = bad)),
                FULL.copy(shadow = FULL.shadow.copy(estimatedPlasmaMgdl = bad)), FULL.copy(shadow = FULL.shadow.copy(fluxCorrectionMmolPerMin = bad)),
                FULL.copy(shadow = FULL.shadow.copy(pSens = bad)), FULL.copy(shadow = FULL.shadow.copy(pAg = bad)),
                FULL.copy(shadow = FULL.shadow.copy(cumulativeUnabsorbedUnits = bad)), FULL.copy(shadow = FULL.shadow.copy(solverLatencyMs = bad)),
                FULL.copy(shadow = FULL.shadow.copy(wallClockMs = bad))
            ).forEach { assertThrows<ShadowFormatException> { ShadowLogCodec.encode(it) } }
        }
    }

    @Test
    fun `only finite JSON numbers are read`() {
        for (bad in listOf("NaN", "\"NaN\"", "Infinity", "-Infinity", "1e999", "-1e999", "\"0.5\"", "0.5f", "0x1p3", "+1", "01", ".5", "1.", "true", "{}", "[1]")) {
            val line = minimal.replace("\"rateUph\":0.5", "\"rateUph\":$bad")
            assertThat(line).isNotEqualTo(minimal)
            val outcome = runCatching { ShadowLogCodec.decode(line) }.exceptionOrNull()
            assertWithMessage("rateUph $bad").that(outcome).isInstanceOf(ShadowFormatException::class.java)
        }
        for ((text, value) in mapOf("0" to 0.0, "5E-1" to 0.5, "12.50" to 12.5, "1e+1" to 10.0)) {
            assertThat(ShadowLogCodec.decode(minimal.replace("\"rateUph\":0.5", "\"rateUph\":$text")).shadow.rateUph).isEqualTo(value)
        }
    }

    @Test
    fun `records that would mislead the analysis are refused both ways`() {
        listOf(
            record(0).copy(schemaVersion = "aapsplus-shadow-v2"), record(0).copy(timestampMs = START / 1000), record(0, scheduled = -1.0),
            record(0, live = live(rate = -1.0)), record(0, live = live(minutes = -1)), record(0, shadow = shadow(smb = -0.1)),
            record(0, shadow = shadow(rate = 1.0, minutes = null)), record(0, shadow = shadow(rate = null, minutes = 30)), record(0, shadow = shadow().copy(wallClockMs = -1.0))
        ).forEach { assertThrows<ShadowFormatException> { ShadowLogCodec.encode(it) } }

        listOf(
            minimal.replace("shadow-v1", "shadow-v2"), minimal.replace("\"schemaVersion\":\"aapsplus-shadow-v1\",", ""), minimal.replace("$START", "${START / 1000}"),
            minimal.replace("\"rateUph\":0.5", "\"rateUph\":-1"), minimal.replace("\"rateUph\":0.5,", ""), minimal.replace("rateUph", "rateUhp"),
            minimal.replace(",\"valid\":true,\"timedOut\":false}}", ",\"timedOut\":false}}")
        ).forEach {
            assertThat(it).isNotEqualTo(minimal)
            assertThrows<ShadowFormatException> { ShadowLogCodec.decode(it) }
        }
    }

    @Test
    fun `malformed lines are reported by number and reading goes on`() {
        val good = ShadowLogCodec.encode(record(0))
        val lines = ShadowLogCodec.read(sequenceOf("\uFEFF$good", "", good.dropLast(20), "not json", "[]", "7", null, "  ${ShadowLogCodec.encode(record(1))}\r")).toList()

        assertThat(lines.filterIsInstance<ShadowLine.Cycle>().map { it.record }).containsExactly(record(0), record(1)).inOrder()
        assertThat(lines.filterIsInstance<ShadowLine.Malformed>().map { it.number }).containsExactly(3L, 4L, 5L, 6L, 7L).inOrder()
    }

    @Test
    fun `the reason of a malformed line does not quote the therapy notes in it`() {
        val line = ShadowLogCodec.encode(record(0, live = live(reason = "private note"))).dropLast(1)
        val malformed = ShadowLogCodec.read(sequenceOf(line)).single() as ShadowLine.Malformed
        assertThat(malformed.reason).isNotEmpty()
        assertThat(malformed.reason).doesNotContain("private")
    }

    @Test
    fun `lines are read one at a time`() {
        var taken = 0
        val endless = generateSequence(0) { it + 1 }.map { taken++; ShadowLogCodec.encode(record(it)) }
        assertThat(ShadowLogCodec.read(endless).take(3).count()).isEqualTo(3)
        assertThat(taken).isEqualTo(3)
    }
}
