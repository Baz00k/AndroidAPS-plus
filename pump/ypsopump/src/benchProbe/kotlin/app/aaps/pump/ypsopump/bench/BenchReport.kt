package app.aaps.pump.ypsopump.bench

/** Lines in the order they happened, except that a failed restore always comes first. */
class BenchReport(private val sink: (String) -> Unit = {}) {

    private val restoreFailures = mutableListOf<String>()
    private val lines = mutableListOf<String>()

    fun line(text: String) {
        lines += text
        sink(text)
    }

    fun restoreFailed(nowHolds: String) {
        val text = "RESTORE FAILED: $nowHolds"
        restoreFailures += text
        sink(text)
    }

    val restoreFailed: Boolean get() = restoreFailures.isNotEmpty()

    fun render(): String = (restoreFailures + lines).joinToString("\n")
}

class ProbeRefusal(message: String) : Exception(message)

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
