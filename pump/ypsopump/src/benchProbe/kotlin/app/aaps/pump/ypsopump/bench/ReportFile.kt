package app.aaps.pump.ypsopump.bench

import java.io.File
import java.io.FileOutputStream

/**
 * Each line is appended as it happens and [sync] forces it to storage, so that a killed process still leaves the lines
 * up to its last pump change. The file is never replaced or truncated.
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

    /** The streamed file stays as it is; the rendered report goes beside it. */
    fun finish(rendered: String): File {
        out.close()
        val final = File(file.parentFile, file.nameWithoutExtension + "-final." + file.extension)
        FileOutputStream(final).use {
            it.write("$rendered\n".toByteArray())
            it.fd.sync()
        }
        return final
    }
}
