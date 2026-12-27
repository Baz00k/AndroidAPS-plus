package app.aaps.pump.ypsopump.session

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDate

class FileSessionStoreTest {

    @TempDir lateinit var dir: File

    private val session = StoredSession("EC:2A:F0:00:00:01", byteArrayOf(1, 2, 3), 7, 1234, (1L shl 32) + 5, keyRejected = true, restartSeen = false)
    private val file get() = File(dir, "s")
    private val folderSyncs = mutableListOf<String?>()

    /** Records, at each folder sync, what the session file then holds. */
    private fun store(syncs: Boolean = true) = FileSessionStore({ file }) { folder ->
        assertThat(folder).isEqualTo(dir)
        folderSyncs += file.takeIf { it.exists() }?.readText()
        syncs
    }

    private val written: String by lazy {
        store().commit(session)
        file.readText().also { folderSyncs.clear() }
    }

    @Test
    fun `a commit is read back by a new store, as after a restart`() {
        assertThat(store().commit(session)).isTrue()

        val loaded = store().load()!!
        assertThat(loaded.address).isEqualTo(session.address)
        assertThat(loaded.sealedKey).isEqualTo(session.sealedKey)
        assertThat(listOf(loaded.rebootCounter, loaded.readFloor, loaded.writeCounter)).containsExactly(7L, 1234L, (1L shl 32) + 5).inOrder()
        assertThat(loaded.keyRejected).isTrue()
        assertThat(loaded.restartSeen).isFalse()
    }

    @Test
    fun `a session file as written before the key's date was kept loads with its key and counters`() {
        file.writeText("address=EC:2A:F0:00:00:01\nsealed_key=AQID\nreboot_counter=7\nread_floor=1234\nwrite_counter=4294967301\nkey_rejected=false\nrestart_seen=true")

        val loaded = store().load()!!

        assertThat(loaded.address).isEqualTo("EC:2A:F0:00:00:01")
        assertThat(loaded.sealedKey).isEqualTo(byteArrayOf(1, 2, 3))
        assertThat(listOf(loaded.rebootCounter, loaded.readFloor, loaded.writeCounter)).containsExactly(7L, 1234L, (1L shl 32) + 5).inOrder()
        assertThat(loaded.keyRejected).isFalse()
        assertThat(loaded.restartSeen).isTrue()
        assertThat(loaded.keyReminderDay).isNull()
    }

    @Test
    fun `the day set for the reminder is read back, none writes no line, and one cut short is no session`() {
        val day = LocalDate.of(2026, 12, 24)
        assertThat(store().commit(session.copy(keyReminderDay = day))).isTrue()
        assertThat(store().load()!!.keyReminderDay).isEqualTo(day)
        file.writeText(file.readText().dropLast(1))
        assertThat(store().load()).isNull()

        assertThat(store().commit(session.copy(keyReminderDay = null))).isTrue()
        assertThat(file.readText()).isEqualTo(written)
    }

    @Test
    fun `the key's date and a restart not yet acknowledged are read back, and a session with no date writes no line for it`() {
        val dated = StoredSession("EC:2A:F0:00:00:01", byteArrayOf(1, 2, 3), 7, 1234, 9, keyRejected = false, restartSeen = true, keyCreatedAt = 1_795_000_000_000L)
        assertThat(store().commit(dated)).isTrue()
        val loaded = store().load()!!
        assertThat(loaded.keyRejected).isFalse()
        assertThat(loaded.restartSeen).isTrue()
        assertThat(loaded.keyCreatedAt).isEqualTo(1_795_000_000_000L)

        assertThat(store().commit(session)).isTrue()
        assertThat(file.readText()).doesNotContain("key_created_at")
        assertThat(store().load()!!.keyCreatedAt).isNull()
    }

    @Test
    fun `the folder is synced after the rename, and a commit whose folder sync fails is not durable`() {
        val first = store()
        assertThat(first.commit(session)).isTrue()
        assertThat(folderSyncs).containsExactly(file.readText())
        assertThat(File(dir, "s.new").exists()).isFalse()

        assertThat(store(syncs = false).commit(session.copy(writeCounter = 99))).isFalse()
        assertThat(store(syncs = false).commit(null)).isFalse()
    }

    @Test
    fun `erasing leaves nothing and syncs the folder`() {
        val store = store()
        store.commit(session)
        folderSyncs.clear()

        assertThat(store.commit(null)).isTrue()

        assertThat(folderSyncs).containsExactly(null)
        assertThat(store.load()).isNull()
    }

    @Test
    fun `a temporary file left by an interrupted commit is deleted on load and not used`() {
        store().commit(session)
        File(dir, "s.new").writeText(written.replace("write_counter=${session.writeCounter}", "write_counter=1"))

        val loaded = store().load()!!

        assertThat(loaded.writeCounter).isEqualTo(session.writeCounter)
        assertThat(File(dir, "s.new").exists()).isFalse()
    }

    @Test
    fun `every truncation of the file is no session`() {
        for (length in 0 until written.length) {
            file.writeText(written.take(length))
            assertThat(store().load()).isNull()
        }
        file.writeText(written)
        assertThat(store().load()).isNotNull()
    }

    @Test
    fun `a file with a damaged line is no session`() {
        val lines = written.split('\n')
        fun with(name: String, value: String) = written.replace(Regex("$name=.*"), "$name=$value")
        val damaged = mapOf(
            "last line twice" to (lines + lines.last()).joinToString("\n"),
            "another line twice" to (lines.dropLast(1) + lines[4]).joinToString("\n"),
            "unknown line more" to (lines + "something=1").joinToString("\n"),
            "unknown line instead" to (lines.dropLast(1) + "something=1").joinToString("\n"),
            "first line missing" to lines.drop(1).joinToString("\n"),
            "empty line more" to (lines + "").joinToString("\n"),
            "sealed key not base64" to with("sealed_key", "not*base64!"),
            "sealed key empty" to with("sealed_key", ""),
            "reboot counter negative" to with("reboot_counter", "-1"),
            "reboot counter above 32 bits" to with("reboot_counter", "${1L shl 32}"),
            "read floor negative" to with("read_floor", "-1"),
            "write counter negative" to with("write_counter", "-1")
        )
        for ((name, text) in damaged) {
            file.writeText(text)
            assertWithMessage(name).that(store().load()).isNull()
        }
        file.writeText(with("reboot_counter", "${(1L shl 32) - 1}"))
        assertThat(store().load()).isNotNull()
    }

}
