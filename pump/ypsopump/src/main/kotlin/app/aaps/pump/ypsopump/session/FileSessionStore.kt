package app.aaps.pump.ypsopump.session

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.Base64

// A file of its own, so that neither a settings export nor a cloud backup carries the key. The write counter must
// survive a crash, so a commit is synced, renamed over the old file, and the folder synced. A file that is not exactly
// what a commit writes loads as no session; only the key's date and the day of its reminder may be missing.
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
        if (lines.size != fields.size || (fields.keys - OPTIONAL_FIELDS) != FIELDS.toSet()) return null
        val sealedKey = try {
            Base64.getDecoder().decode(fields.getValue(SEALED_KEY))
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (sealedKey.isEmpty()) return null
        val reminderDay = try {
            fields[KEY_REMINDER_DAY]?.let(LocalDate::parse)
        } catch (_: DateTimeParseException) {
            return null
        }
        return StoredSession(
            address = fields.getValue(ADDRESS).takeIf { it.isNotEmpty() } ?: return null,
            sealedKey = sealedKey,
            rebootCounter = fields.getValue(REBOOT).toLongOrNull()?.takeIf { it in 0..U32_MAX } ?: return null,
            readFloor = fields.getValue(READ_FLOOR).toLongOrNull()?.takeIf { it >= 0 } ?: return null,
            writeCounter = fields.getValue(WRITE).toLongOrNull()?.takeIf { it >= 0 } ?: return null,
            keyRejected = fields.getValue(KEY_REJECTED).toBooleanStrictOrNull() ?: return null,
            restartSeen = fields.getValue(RESTART_SEEN).toBooleanStrictOrNull() ?: return null,
            keyCreatedAt = fields[KEY_CREATED_AT]?.let { it.toLongOrNull() ?: return null },
            keyReminderDay = reminderDay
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

    private fun render(session: StoredSession): String = listOfNotNull(
        ADDRESS to session.address,
        SEALED_KEY to Base64.getEncoder().encodeToString(session.sealedKey),
        REBOOT to session.rebootCounter,
        READ_FLOOR to session.readFloor,
        WRITE to session.writeCounter,
        KEY_REJECTED to session.keyRejected,
        RESTART_SEEN to session.restartSeen,
        session.keyCreatedAt?.let { KEY_CREATED_AT to it },
        session.keyReminderDay?.let { KEY_REMINDER_DAY to it }
    ).joinToString("\n") { (name, value) -> "$name=$value" }

    private companion object {

        const val ADDRESS = "address"
        const val SEALED_KEY = "sealed_key"
        const val REBOOT = "reboot_counter"
        const val READ_FLOOR = "read_floor"
        const val WRITE = "write_counter"
        const val KEY_REJECTED = "key_rejected"
        const val RESTART_SEEN = "restart_seen"
        const val KEY_CREATED_AT = "key_created_at"
        const val KEY_REMINDER_DAY = "key_reminder_day"
        const val U32_MAX = 0xFFFF_FFFFL
        val FIELDS = listOf(ADDRESS, SEALED_KEY, REBOOT, READ_FLOOR, WRITE, KEY_REJECTED, RESTART_SEEN)
        val OPTIONAL_FIELDS = setOf(KEY_CREATED_AT, KEY_REMINDER_DAY)
    }
}

/** On Linux a rename is durable only once its folder is synced. */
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
