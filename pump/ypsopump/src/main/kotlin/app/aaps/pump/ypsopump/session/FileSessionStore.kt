package app.aaps.pump.ypsopump.session

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Base64

/**
 * A file of its own, outside the app's preferences and backups, so neither a settings export nor a cloud backup
 * carries it. Each commit is written to a temporary file and synced, renamed over the old one, then the folder is
 * synced so the rename holds. A file that is not exactly what a commit writes loads as no session.
 */
class FileSessionStore(
    location: () -> File,
    private val syncFolder: (File) -> Boolean = ::syncFolderWithOs
) : SessionStore {

    private val file by lazy(location)
    private val temporary by lazy { File(file.parentFile, file.name + ".new") }

    override fun load(): StoredSession? = try {
        if (temporary.exists()) temporary.delete()
        if (!file.exists()) null else parse(file.readText(Charsets.UTF_8))
    } catch (_: IOException) {
        null
    }

    private fun parse(text: String): StoredSession? {
        val lines = text.split('\n')
        val fields = lines.associate { it.substringBefore('=', missingDelimiterValue = "") to it.substringAfter('=') }
        if (lines.size != FIELDS.size || fields.keys != FIELDS.toSet()) return null
        val sealedKey = try {
            Base64.getDecoder().decode(fields.getValue(SEALED_KEY))
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (sealedKey.isEmpty()) return null
        return StoredSession(
            address = fields.getValue(ADDRESS).takeIf { it.isNotEmpty() } ?: return null,
            sealedKey = sealedKey,
            rebootCounter = fields.getValue(REBOOT).toLongOrNull() ?: return null,
            readFloor = fields.getValue(READ_FLOOR).toLongOrNull() ?: return null,
            writeCounter = fields.getValue(WRITE).toLongOrNull() ?: return null,
            floorUnknown = fields.getValue(FLOOR_UNKNOWN).toBooleanStrictOrNull() ?: return null,
            keyRejected = fields.getValue(KEY_REJECTED).toBooleanStrictOrNull() ?: return null
        )
    }

    override fun commit(session: StoredSession?): Boolean = try {
        if (session == null) (!file.exists() || file.delete()) && syncFolder(file.parentFile!!)
        else {
            FileOutputStream(temporary).use { out ->
                out.write(render(session).toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            temporary.renameTo(file) && syncFolder(file.parentFile!!)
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
        val FIELDS = listOf(ADDRESS, SEALED_KEY, REBOOT, READ_FLOOR, WRITE, FLOOR_UNKNOWN, KEY_REJECTED)
    }
}

/** fsync of the folder's own descriptor, which makes a rename inside it durable on Linux. */
private fun syncFolderWithOs(folder: File): Boolean = try {
    val descriptor = Os.open(folder.path, OsConstants.O_RDONLY, 0)
    try {
        Os.fsync(descriptor)
    } finally {
        Os.close(descriptor)
    }
    true
} catch (_: ErrnoException) {
    false
}
