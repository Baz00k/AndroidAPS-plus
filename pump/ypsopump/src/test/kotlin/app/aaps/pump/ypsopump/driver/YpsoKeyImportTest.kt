package app.aaps.pump.ypsopump.driver

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class YpsoKeyImportTest {

    // Synthetic: serial 10123456 gives the address EC:2A:F0 followed by 123456 as three octets.
    private val paired = YpsoIdentity("10123456", "EC:2A:F0:01:E2:40")
    private val keyHex = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"

    private fun file(serial: String = paired.serial, mac: String = paired.address, key: String = keyHex, version: String = "1") =
        """{"schema_version": $version, "pump": {"mac": "$mac", "serial": "$serial"}, "shared_key": "$key",
           "created_at": "2026-01-01T00:00:00+00:00", "captured_at": "2026-01-01T00:00:00+00:00", "reboot_counter": null,
           "source": {"profile": "x", "package": "x", "app_version": "x", "identity": "x"}}"""

    @Test
    fun `an identity is a YpsoPump name whose serial gives the address`() {
        assertThat(YpsoIdentity.of("YpsoPump_10123456", "EC:2A:F0:01:E2:40")).isEqualTo(paired)
        assertThat(YpsoIdentity.of("YpsoPump_10123456", "EC:2A:F0:01:E2:41")).isNull()
        assertThat(YpsoIdentity.of("mylife YpsoPump 123456", "EC:2A:F0:01:E2:40")).isNull()
        assertThat(YpsoIdentity.of("YpsoPump_20123456", "EC:2A:F0:01:E2:40")).isNull()
    }

    @Test
    fun `a session file for the paired pump is accepted when the pump's address was given in lower case`() {
        val lowerCase = YpsoIdentity.of("YpsoPump_10123456", "ec:2a:f0:01:e2:40")!!
        assertThat(lowerCase).isEqualTo(paired)
        assertThat(YpsoKeyImport.parse(file(), lowerCase)).isInstanceOf(KeyImport.Candidate::class.java)
    }

    @Test
    fun `64 hex characters are a key for the paired pump`() {
        val read = YpsoKeyImport.parse("  $keyHex\n", paired) as KeyImport.Candidate
        assertThat(read.key).isEqualTo(keyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        assertThat(read.pump).isNull()
    }

    @Test
    fun `a session file gives the date its key was made, and a date that cannot be read gives the key without one`() {
        val read = YpsoKeyImport.parse(file(), paired) as KeyImport.Candidate
        assertThat(read.createdAt).isEqualTo(1_767_225_600_000L)
        val shifted = YpsoKeyImport.parse(file().replace("2026-01-01T00:00:00+00:00\", \"captured", "2026-01-01T02:00:00+02:00\", \"captured"), paired) as KeyImport.Candidate
        assertThat(shifted.createdAt).isEqualTo(1_767_225_600_000L)

        for (unreadable in listOf("\"created_at\": \"1 January\",", "\"created_at\": 1767225600,", "\"created_at\": null,", "")) {
            val text = file().replace("\"created_at\": \"2026-01-01T00:00:00+00:00\",", unreadable)
            val withoutDate = YpsoKeyImport.parse(text, paired) as KeyImport.Candidate
            assertThat(withoutDate.createdAt).isNull()
            assertThat(withoutDate.key).isEqualTo(keyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        }
        assertThat((YpsoKeyImport.parse(keyHex, paired) as KeyImport.Candidate).createdAt).isNull()
    }

    @Test
    fun `anything else given as a key is refused`() {
        assertThat(YpsoKeyImport.parse(keyHex.dropLast(1), paired)).isEqualTo(KeyImport.Invalid(KeyImport.Reason.NOT_A_KEY))
        assertThat(YpsoKeyImport.parse(keyHex + "0", paired)).isEqualTo(KeyImport.Invalid(KeyImport.Reason.NOT_A_KEY))
        assertThat(YpsoKeyImport.parse("zz" + keyHex.drop(2), paired)).isEqualTo(KeyImport.Invalid(KeyImport.Reason.NOT_A_KEY))
        assertThat(YpsoKeyImport.parse("0".repeat(64), paired)).isEqualTo(KeyImport.Invalid(KeyImport.Reason.ZERO_KEY))
    }

    @Test
    fun `a session file of the paired pump gives its key`() {
        val read = YpsoKeyImport.parse(file(mac = paired.address.lowercase()), paired) as KeyImport.Candidate
        assertThat(read.pump).isEqualTo(paired)
        assertThat(read.key.size).isEqualTo(32)
    }

    @Test
    fun `a session file of another pump is refused`() {
        assertThat(YpsoKeyImport.parse(file(serial = "10000001", mac = "EC:2A:F0:00:00:01"), paired))
            .isEqualTo(KeyImport.Invalid(KeyImport.Reason.OTHER_PUMP))
    }

    @Test
    fun `a session file whose serial and address do not belong together is refused`() {
        assertThat(YpsoKeyImport.parse(file(mac = "EC:2A:F0:00:00:01"), paired)).isEqualTo(KeyImport.Invalid(KeyImport.Reason.IDENTITY_INCONSISTENT))
    }

    @Test
    fun `a file that is not a session file of schema version 1 is refused`() {
        assertThat(YpsoKeyImport.parse(file(version = "2"), paired)).isEqualTo(KeyImport.Invalid(KeyImport.Reason.NOT_A_SESSION_FILE))
        assertThat(YpsoKeyImport.parse(file(version = "\"1\""), paired)).isEqualTo(KeyImport.Invalid(KeyImport.Reason.NOT_A_SESSION_FILE))
        assertThat(YpsoKeyImport.parse("{\"schema_version\": 1}", paired)).isEqualTo(KeyImport.Invalid(KeyImport.Reason.NOT_A_SESSION_FILE))
        assertThat(YpsoKeyImport.parse("{not json", paired)).isEqualTo(KeyImport.Invalid(KeyImport.Reason.NOT_A_SESSION_FILE))
        assertThat(YpsoKeyImport.parse(file(key = "abcd"), paired)).isEqualTo(KeyImport.Invalid(KeyImport.Reason.NOT_A_KEY))
    }
}
