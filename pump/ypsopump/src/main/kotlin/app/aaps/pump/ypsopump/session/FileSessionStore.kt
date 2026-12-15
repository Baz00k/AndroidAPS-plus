package app.aaps.pump.ypsopump.session

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Base64

/**
 * A file of its own, outside the app's preferences and backups, so neither a settings export nor a cloud backup
 * carries it. Each commit is written to a temporary file, synced to disk, then renamed over the old one.
 */
class FileSessionStore(location: () -> File) : SessionStore {

    private val file by lazy(location)

    override fun load(): StoredSession? = try {
        if (!file.exists()) null else parse(file.readLines().associate { it.substringBefore('=') to it.substringAfter('=') })
    } catch (_: IOException) {
        null
    }

    private fun parse(fields: Map<String, String>): StoredSession? {
        return StoredSession(
            address = fields[ADDRESS] ?: return null,
            sealedKey = fields[SEALED_KEY]?.let { Base64.getDecoder().decode(it) } ?: return null,
            rebootCounter = fields[REBOOT]?.toLongOrNull() ?: return null,
            readFloor = fields[READ_FLOOR]?.toLongOrNull() ?: return null,
            writeCounter = fields[WRITE]?.toLongOrNull() ?: return null,
            floorUnknown = fields[FLOOR_UNKNOWN]?.toBooleanStrictOrNull() ?: return null,
            keyRejected = fields[KEY_REJECTED]?.toBooleanStrictOrNull() ?: return null
        )
    }

    override fun commit(session: StoredSession?): Boolean = try {
        if (session == null) !file.exists() || file.delete()
        else {
            val temporary = File(file.parentFile, file.name + ".new")
            FileOutputStream(temporary).use { out ->
                out.write(render(session).toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            temporary.renameTo(file)
        }
    } catch (_: IOException) {
        false
    }

    private fun render(session: StoredSession): String = listOf(
        ADDRESS to session.address,
        SEALED_KEY to Base64.getEncoder().encodeToString(session.sealedKey),
        REBOOT to session.rebootCounter,
        READ_FLOOR to session.readFloor,
        WRITE to session.writeCounter,
        FLOOR_UNKNOWN to session.floorUnknown,
        KEY_REJECTED to session.keyRejected
    ).joinToString("\n") { (name, value) -> "$name=$value" }

    private companion object {

        const val ADDRESS = "address"
        const val SEALED_KEY = "sealed_key"
        const val REBOOT = "reboot_counter"
        const val READ_FLOOR = "read_floor"
        const val WRITE = "write_counter"
        const val FLOOR_UNKNOWN = "floor_unknown"
        const val KEY_REJECTED = "key_rejected"
    }
}
