package app.aaps.pump.ypsopump.session

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class FileSessionStoreTest {

    @TempDir lateinit var dir: File

    private val session = StoredSession("EC:2A:F0:00:00:01", byteArrayOf(1, 2, 3), 7, 1234, (1L shl 32) + 5, floorUnknown = false, keyRejected = true)

    @Test
    fun `a commit is read back by a new store, as after a restart`() {
        assertThat(FileSessionStore { File(dir, "s") }.commit(session)).isTrue()

        val loaded = FileSessionStore { File(dir, "s") }.load()!!
        assertThat(loaded.address).isEqualTo(session.address)
        assertThat(loaded.sealedKey).isEqualTo(session.sealedKey)
        assertThat(listOf(loaded.rebootCounter, loaded.readFloor, loaded.writeCounter)).containsExactly(7L, 1234L, (1L shl 32) + 5).inOrder()
        assertThat(loaded.floorUnknown).isFalse()
        assertThat(loaded.keyRejected).isTrue()
    }

    @Test
    fun `erasing leaves nothing, and a damaged file is no session`() {
        val store = FileSessionStore { File(dir, "s") }
        store.commit(session)
        assertThat(store.commit(null)).isTrue()
        assertThat(store.load()).isNull()

        File(dir, "s").writeText("address=EC:2A:F0:00:00:01\nwrite_counter=9")
        assertThat(store.load()).isNull()
    }
}
