package app.aaps.pump.ypsopump.bench

import java.io.File
import java.io.FileOutputStream

/**
 * The report on disk while the run goes: each line is appended as it happens, and [sync] forces it to storage, so a
 * killed process still leaves the lines up to its last pump change. [finish] replaces it with the rendered report,
 * whose first lines are any failed restore.
 */
class ReportFile(private val file: File) {

    private val out = FileOutputStream(file, true)

    fun line(text: String) {
        out.write("$text\n".toByteArray())
        out.flush()
    }

    fun sync() {
        out.fd.sync()
    }

    fun finish(rendered: String) {
        out.close()
        val next = File(file.parentFile, "${file.name}.tmp")
        next.writeText("$rendered\n")
        if (!next.renameTo(file)) file.writeText("$rendered\n")
    }
}
